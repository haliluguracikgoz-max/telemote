#!/usr/bin/env node
// Self-test for the Roku mock and the shared fixtures. Node >= 22, no dependencies.
//   node tools/mock-tvs/roku/selftest.mjs [--verbose]
// 1. Checks shared/protocol-fixtures/roku/manifest.json: structure, sources, body files, and every
//    "expect" block against the reference client rules in lib/reference.mjs.
// 2. Replays every mock-backed fixture against an in-process mock and compares status line,
//    headers and body byte for byte; replays the SSDP fixtures over UDP.
// 3. Runs end-to-end flows (text entry, deep links, channels, volume, power and Wake-on-LAN,
//    Control by mobile apps modes, request validation, keep-alive, admin API, CLI).
// Exit code 0 when everything passes, 1 otherwise.
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import fs from 'node:fs';
import net from 'node:net';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { LIMITED_REFUSAL_BODY, parseMagicPacket } from './lib/ecp.mjs';
import { startMockRoku } from './lib/mock.mjs';
import { crc32, iconPngForApp } from './lib/png.mjs';
import { rawHttp, rawHttpPipelined, serializeRequest, udpExchange, udpSend } from './lib/rawClient.mjs';
import * as R from './lib/reference.mjs';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const FIXTURES = path.resolve(HERE, '../../../shared/protocol-fixtures/roku');
const VERBOSE = process.argv.includes('--verbose');
const DEVICE_HOST = '192.168.1.134:8060';

// ------------------------------------------------------------------ tiny runner
const results = [];
let currentSection = '';
function section(title) {
  currentSection = title;
  console.log(`\n${title}`);
}
async function test(name, fn) {
  try {
    await fn();
    results.push({ section: currentSection, name, ok: true });
    if (VERBOSE) console.log(`  ok   ${name}`);
  } catch (error) {
    results.push({ section: currentSection, name, ok: false });
    console.log(`  FAIL ${name}\n       ${String(error?.stack ?? error).split('\n').slice(0, 12).join('\n       ')}`);
  }
}
function sectionSummary() {
  const mine = results.filter((r) => r.section === currentSection);
  const failed = mine.filter((r) => !r.ok).length;
  console.log(`  ${mine.length - failed}/${mine.length} passed`);
}
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

// ------------------------------------------------------------------ fixture access
const readFixture = (rel) => fs.readFileSync(path.join(FIXTURES, rel));
const manifestText = fs.readFileSync(path.join(FIXTURES, 'manifest.json'), 'utf8');
const manifest = JSON.parse(manifestText);
const header = (headers, name) => headers.find(([k]) => k.toLowerCase() === name.toLowerCase())?.[1];
const CONFIDENCE = ['documented', 'observed', 'modelled'];

function parseOrReject(parser, bytes) {
  try {
    return { result: 'accept', [parser]: R.PARSERS[parser](bytes) };
  } catch {
    return { result: 'reject' };
  }
}

function ssdpOrReject(bytes, from) {
  try {
    return { result: 'accept', ssdp: R.parseSsdpResponse(bytes, from) };
  } catch {
    return { result: 'reject' };
  }
}

/** Minimal PNG check: signature, chunk CRCs, IHDR first, IEND last. Returns { width, height }. */
function checkPng(buf) {
  assert.ok(buf.subarray(0, 8).equals(Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a])), 'PNG signature');
  let offset = 8;
  const types = [];
  let size = null;
  while (offset < buf.length) {
    const length = buf.readUInt32BE(offset);
    const type = buf.subarray(offset + 4, offset + 8).toString('ascii');
    const data = buf.subarray(offset + 8, offset + 8 + length);
    const crc = buf.readUInt32BE(offset + 8 + length);
    assert.equal(crc, crc32(buf.subarray(offset + 4, offset + 8 + length)), `CRC of ${type}`);
    if (type === 'IHDR') size = { width: data.readUInt32BE(0), height: data.readUInt32BE(4) };
    types.push(type);
    offset += 12 + length;
  }
  assert.equal(offset, buf.length, 'no trailing bytes');
  assert.equal(types[0], 'IHDR');
  assert.equal(types.at(-1), 'IEND');
  return size;
}

// ================================================================== 1. manifest
section('1. Fixture manifest (shared/protocol-fixtures/roku)');

await test('manifest is UTF-8 JSON with LF line ends and a final newline', () => {
  assert.ok(!manifestText.includes('\r'), 'no CR characters');
  assert.ok(manifestText.endsWith('\n'));
  assert.ok(manifestText.charCodeAt(0) !== 0xfeff, 'no BOM');
  assert.equal(manifest.format, 'telemote-protocol-fixtures');
  assert.equal(manifest.formatVersion, 1);
  assert.equal(manifest.brand, 'roku');
});

const allEntries = [
  ...manifest.http.map((e) => ['http', e]),
  ...manifest.ssdp.requests.map((e) => ['ssdp.requests', e]),
  ...manifest.ssdp.responses.map((e) => ['ssdp.responses', e]),
  ...manifest.parsing.map((e) => ['parsing', e]),
  ...manifest.encoding.map((e) => ['encoding', e]),
];

await test('ids are unique and kebab-case', () => {
  const seen = new Set();
  for (const [where, e] of allEntries) {
    assert.match(e.id, /^[a-z0-9]+(?:[-.][a-z0-9]+)*$/, `${where}: ${e.id}`);
    assert.ok(!seen.has(e.id), `duplicate id ${e.id}`);
    seen.add(e.id);
  }
});

await test('every basis key names a source, every source is used, confidence is known', () => {
  const used = new Set();
  for (const [where, e] of allEntries) {
    if (where === 'parsing' || where === 'encoding') continue;
    assert.ok(CONFIDENCE.includes(e.confidence), `${e.id}: confidence ${e.confidence}`);
    assert.ok(Array.isArray(e.basis) && e.basis.length > 0, `${e.id}: basis`);
    for (const key of e.basis) {
      assert.ok(manifest.sources[key], `${e.id}: unknown source ${key}`);
      used.add(key);
    }
  }
  for (const key of Object.keys(manifest.sources)) {
    assert.ok(used.has(key), `source ${key} is never used`);
    assert.match(manifest.sources[key], /^https?:\/\//);
  }
});

await test('body files: all referenced files exist and every file is referenced', () => {
  const referenced = new Set(manifest.http.map((c) => c.response?.bodyFile).filter(Boolean));
  for (const rel of referenced) assert.ok(fs.existsSync(path.join(FIXTURES, rel)), `missing ${rel}`);
  for (const name of fs.readdirSync(path.join(FIXTURES, 'bodies'))) {
    assert.ok(referenced.has(`bodies/${name}`), `unreferenced bodies/${name}`);
  }
});

await test('XML body files are UTF-8 without BOM, LF only, with a final newline', () => {
  for (const name of fs.readdirSync(path.join(FIXTURES, 'bodies')).filter((n) => n.endsWith('.xml'))) {
    const buf = readFixture(`bodies/${name}`);
    assert.ok(!buf.includes(0x0d), `${name}: CR found`);
    assert.ok(buf.at(-1) === 0x0a, `${name}: final newline`);
    assert.ok(!(buf[0] === 0xef && buf[1] === 0xbb && buf[2] === 0xbf), `${name}: BOM`);
    new TextDecoder('utf-8', { fatal: true }).decode(buf);
    R.parseXml(buf);
  }
});

for (const c of manifest.http) {
  await test(`http ${c.id}: request, response and expect are consistent`, () => {
    const req = c.request;
    assert.ok(['GET', 'POST'].includes(req.method), 'method');
    assert.match(req.target, /^\//, 'target starts with /');
    const host = header(req.headers, 'Host');
    assert.ok(host, 'Host header');
    const hostName = host.startsWith('[') ? host.slice(1, host.indexOf(']')) : host.split(':')[0];
    if (net.isIP(hostName) === 0) assert.equal(c.expect.outcome, 'forbidden', 'a host name in Host is refused');
    assert.equal(req.body, '', 'ECP requests have no body');
    if (req.method === 'POST') assert.equal(header(req.headers, 'Content-Length'), '0', 'POST sends Content-Length: 0');
    assert.ok(R.OUTCOMES.includes(c.expect.outcome), `outcome ${c.expect.outcome}`);
    if (c.response === null) {
      assert.equal(c.expect.outcome, 'unreachable');
      assert.equal(c.parser, undefined);
      return;
    }
    const res = c.response;
    const sources = ['body', 'bodyFile', 'bodyBase64'].filter((k) => k in res);
    assert.equal(sources.length, 1, 'exactly one body source');
    const body = R.fixtureBytes(res, readFixture);
    assert.equal(header(res.headers, 'Content-Length'), String(body.length), 'Content-Length matches the body');
    assert.equal(R.classifyResponse({ status: res.status, body }), c.expect.outcome, 'classification');
    if (c.expect.outcome === 'limitedMode') {
      assert.equal(body.toString('utf8'), LIMITED_REFUSAL_BODY);
      assert.equal(res.status, 403);
      assert.equal(header(res.headers, 'Content-Type'), 'text/plain; charset="utf-8"');
    }
    if (c.parser) {
      assert.equal(header(res.headers, 'Content-Type'), 'text/xml; charset="utf-8"');
      assert.deepEqual(R.PARSERS[c.parser](body), c.expect[c.parser], `${c.parser} parse result`);
    } else {
      assert.deepEqual(Object.keys(c.expect), ['outcome'], 'no parser, so expect has only an outcome');
    }
    if (res.bodyFile?.endsWith('.png')) {
      assert.match(header(res.headers, 'Content-Type'), /^image\//);
      checkPng(body);
    }
    if (c.mock === null) assert.equal(c.confidence, 'observed', 'cases without a mock are verbatim observations');
  });
}

await test('icon fixture is the mock\'s deterministic icon (32x24 PNG)', () => {
  const body = readFixture('bodies/icon-12.png');
  assert.deepEqual(checkPng(body), { width: 32, height: 24 });
  assert.ok(body.equals(iconPngForApp('12')));
});

const responseIds = new Set(manifest.ssdp.responses.map((r) => r.id));
for (const r of manifest.ssdp.requests) {
  await test(`ssdp request ${r.id}: well-formed M-SEARCH`, () => {
    assert.match(r.datagram, /^M-SEARCH \* HTTP\/1\.1\r\n/);
    assert.ok(r.datagram.endsWith('\r\n\r\n'), 'ends with an empty line');
    assert.ok(!/[^\r]\n/.test(r.datagram), 'CRLF line ends');
    assert.match(r.destination, /^[0-9.]+:\d+$/);
    assert.ok(r.mock.answer === null || responseIds.has(r.mock.answer), `answer ${r.mock.answer} exists`);
  });
}
for (const r of manifest.ssdp.responses) {
  await test(`ssdp response ${r.id}: expect matches the parse rules`, () => {
    const sources = ['datagram', 'datagramBase64', 'generate'].filter((k) => k in r);
    assert.equal(sources.length, 1, 'exactly one datagram source');
    assert.deepEqual(ssdpOrReject(R.fixtureBytes(r, readFixture, 'datagram'), r.from), r.expect);
  });
}
for (const p of manifest.parsing) {
  await test(`parsing ${p.id}: ${p.expect.result}`, () => {
    assert.ok(R.PARSERS[p.parser], `parser ${p.parser}`);
    assert.deepEqual(parseOrReject(p.parser, R.fixtureBytes(p, readFixture)), p.expect);
  });
}
for (const e of manifest.encoding) {
  await test(`encoding ${e.id}`, () => {
    switch (e.kind) {
      case 'key':
        return assert.deepEqual([R.keyTarget(e.action, e.key)], e.expect.targets);
      case 'text':
        return assert.deepEqual(R.literalKeypressTargets(e.text), e.expect.targets);
      case 'launch':
        return assert.deepEqual([R.launchTarget(e.appId, e.params)], e.expect.targets);
      case 'icon':
        return assert.deepEqual([R.iconTarget(e.appId)], e.expect.targets);
      case 'magicPacket': {
        const packet = Buffer.from(e.expect.packetBase64, 'base64');
        assert.equal(packet.length, 102);
        assert.ok(R.magicPacket(e.mac).equals(packet));
        assert.equal(parseMagicPacket(packet), R.normaliseMac(e.mac));
        return undefined;
      }
      default:
        throw new Error(`unknown kind ${e.kind}`);
    }
  });
}
sectionSummary();

// ================================================================== 2. replay against the mock
const mock = await startMockRoku({ host: '127.0.0.1', port: 0, ssdpPort: 0, wolPort: 0, quiet: true });
const port = mock.httpPort;

async function adminCall(method, target) {
  const res = await rawHttp({ port, bytes: serializeRequest({ method, target, headers: [['Host', '127.0.0.1']] }) });
  return { status: res.status, json: JSON.parse(res.body.toString('utf8')) };
}
async function admin(method, target) {
  const { status, json } = await adminCall(method, target);
  if (status !== 200) throw new Error(`${method} ${target}: ${status} ${JSON.stringify(json)}`);
  return json;
}
async function setup({ profile = 'tv', set = [] } = {}) {
  await admin('POST', `/__mock/reset?profile=${profile}`);
  if (set.length) await admin('POST', `/__mock/set?${new URLSearchParams(set)}`);
}
const state = () => admin('GET', '/__mock/state');
async function ecp(method, target, host = DEVICE_HOST, extraHeaders = []) {
  const headers = [['Host', host], ...(method === 'POST' ? [['Content-Length', '0']] : []), ...extraHeaders];
  return rawHttp({ port, bytes: serializeRequest({ method, target, headers }) });
}
async function ecpOutcome(method, target, host) {
  const res = await ecp(method, target, host);
  return res.closed ? 'unreachable' : R.classifyResponse(res);
}
async function query(target, parser) {
  const res = await ecp('GET', target);
  assert.equal(res.status, 200, `${target} -> ${res.status}`);
  return R.PARSERS[parser](res.body);
}
async function waitFor(predicate, what, timeoutMs = 2000) {
  const start = Date.now();
  while (Date.now() - start < timeoutMs) {
    if (await predicate()) return;
    await sleep(20);
  }
  throw new Error(`timed out waiting for ${what}`);
}

section('2. Fixture replay against the mock (byte for byte)');
for (const c of manifest.http.filter((x) => x.mock)) {
  await test(`replay ${c.id}`, async () => {
    await setup(c.mock);
    const bytes = serializeRequest({ ...c.request, body: Buffer.from(c.request.body, 'utf8') });
    const res = await rawHttp({ port, bytes });
    if (c.response === null) {
      assert.deepEqual(res, { closed: true }, 'connection closed without an answer');
      return;
    }
    assert.ok(!res.closed, 'got an answer');
    assert.equal(res.status, c.response.status, 'status');
    assert.equal(res.reason, c.response.reason, 'reason phrase');
    assert.deepEqual(res.headers, c.response.headers, 'headers (names, order, values)');
    assert.ok(res.body.equals(R.fixtureBytes(c.response, readFixture)), 'body bytes');
  });
}
const responsesById = new Map(manifest.ssdp.responses.map((r) => [r.id, r]));
for (const r of manifest.ssdp.requests) {
  await test(`replay ssdp ${r.id}`, async () => {
    await setup(r.mock);
    const answer = await udpExchange({ port: mock.ssdpPort, datagram: Buffer.from(r.datagram, 'latin1'), waitMs: r.mock.answer ? 1500 : 300 });
    if (r.mock.answer === null) {
      assert.equal(answer, null, 'no answer');
      return;
    }
    assert.ok(answer, 'an answer arrived');
    const normalised = answer.toString('latin1').replace(`http://127.0.0.1:${port}/`, `http://${DEVICE_HOST}/`);
    assert.equal(normalised, responsesById.get(r.mock.answer).datagram);
  });
}
sectionSummary();

// ================================================================== 3. flows
section('3. Flows');

await test('navigation keys are logged in order with their events', async () => {
  await setup();
  for (const key of ['Up', 'Down', 'Select', 'Back']) assert.equal((await ecp('POST', `/keypress/${key}`)).status, 202);
  const { entries } = await admin('GET', '/__mock/log');
  assert.deepEqual(
    entries.map((e) => e.event.key),
    ['Up', 'Down', 'Select', 'Back'],
  );
  assert.ok(entries.every((e) => e.method === 'POST' && e.status === 202 && typeof e.seq === 'number' && e.time));
});

for (const e of manifest.encoding.filter((x) => x.kind === 'text')) {
  await test(`text entry round trip: ${e.id}`, async () => {
    await setup();
    for (const target of e.expect.targets) assert.equal((await ecp('POST', target)).status, 202, target);
    const expected = [...e.text.normalize('NFC')].filter((ch) => !/[\u0000-\u001F\u007F-\u009F]/.test(ch)).join('');
    assert.equal((await state()).textBuffer, expected);
  });
}

await test('Backspace deletes the last character, Lit_ with two characters is noted', async () => {
  await setup({ set: [['text', 'Roku']] });
  await ecp('POST', '/keypress/Backspace');
  assert.equal((await state()).textBuffer, 'Rok');
  await ecp('POST', '/keypress/Lit_ab');
  const { entries } = await admin('GET', '/__mock/log');
  assert.match(entries.at(-1).note, /more than one character/);
  assert.equal((await state()).textBuffer, 'Rokab');
});

await test('deep link starts playback; Play, Fwd, Rev and Home change the player state', async () => {
  await setup();
  const res = await ecp('POST', R.launchTarget('151908', [['contentId', 'a1b2c3d4e5f60718'], ['mediaType', 'episode']]));
  assert.equal(res.status, 200);
  assert.equal((await query('/query/active-app', 'activeApp')).appId, '151908');
  let player = await query('/query/media-player', 'mediaPlayer');
  assert.equal(player.state, 'play');
  assert.equal(player.appId, '151908');
  await ecp('POST', '/keypress/Play');
  assert.equal((await query('/query/media-player', 'mediaPlayer')).state, 'pause');
  await ecp('POST', '/keypress/Play');
  await ecp('POST', '/keypress/Fwd');
  await ecp('POST', '/keypress/Fwd');
  await ecp('POST', '/keypress/Rev');
  player = await query('/query/media-player', 'mediaPlayer');
  assert.equal(player.state, 'play');
  assert.equal(player.positionMs, 10_000);
  await ecp('POST', '/keypress/Home');
  assert.equal((await query('/query/active-app', 'activeApp')).isHome, true);
  assert.equal((await query('/query/media-player', 'mediaPlayer')).state, 'close');
  const launch = (await admin('GET', '/__mock/log')).entries.find((x) => x.event?.type === 'launch');
  assert.deepEqual(launch.event, { type: 'launch', appId: '151908', params: [['contentId', 'a1b2c3d4e5f60718'], ['mediaType', 'episode']] });
});

await test('live TV: tune by number, ChannelUp/Down skip hidden channels and wrap', async () => {
  await setup();
  assert.equal((await ecp('POST', R.launchTarget('tvinput.dtv', [['ch', '7.1']]))).status, 200);
  let ch = await query('/query/tv-active-channel', 'tvActiveChannel');
  assert.deepEqual([ch.number, ch.activeInput, ch.programTitle], ['7.1', true, 'Evening News']);
  await ecp('POST', '/keypress/ChannelUp');
  assert.equal((await query('/query/tv-active-channel', 'tvActiveChannel')).number, '11.1', 'skips hidden 9.1');
  await ecp('POST', '/keypress/ChannelUp');
  assert.equal((await query('/query/tv-active-channel', 'tvActiveChannel')).number, '2.1', 'wraps around');
  await ecp('POST', '/keypress/ChannelDown');
  assert.equal((await query('/query/tv-active-channel', 'tvActiveChannel')).number, '11.1');
  const channels = await query('/query/tv-channels', 'tvChannels');
  assert.deepEqual(channels.filter((c) => c.userHidden).map((c) => c.number), ['9.1']);
  await ecp('POST', '/keypress/InputHDMI1');
  assert.equal((await query('/query/active-app', 'activeApp')).appId, 'tvinput.hdmi1');
  ch = await query('/query/tv-active-channel', 'tvActiveChannel');
  assert.equal(ch.activeInput, false);
  assert.equal(ch.programTitle, null);
});

await test('input keys: a missing input is accepted without effect and noted', async () => {
  await setup({ set: [['activeApp', '12']] });
  assert.equal((await ecp('POST', '/keypress/InputHDMI4')).status, 202);
  assert.equal((await query('/query/active-app', 'activeApp')).appId, '12');
  const press = (await admin('GET', '/__mock/log')).entries.find((x) => x.event?.key === 'InputHDMI4');
  assert.match(press.note, /no tvinput.hdmi4/);
  await ecp('POST', '/keypress/InputTuner');
  assert.equal((await query('/query/active-app', 'activeApp')).appId, 'tvinput.dtv');
  assert.equal((await ecp('POST', '/launch/tvinput.hdmi2')).status, 200);
  assert.equal((await query('/query/active-app', 'activeApp')).name, 'HDMI 2');
});

await test('volume keys change query/audio-device', async () => {
  await setup({ set: [['volume', '18']] });
  await ecp('POST', '/keypress/VolumeUp');
  await ecp('POST', '/keypress/VolumeUp');
  assert.deepEqual(await query('/query/audio-device', 'audioDevice'), { volume: 20, muted: false });
  await ecp('POST', '/keypress/VolumeMute');
  assert.deepEqual(await query('/query/audio-device', 'audioDevice'), { volume: 20, muted: true });
  await ecp('POST', '/keypress/VolumeDown');
  assert.deepEqual(await query('/query/audio-device', 'audioDevice'), { volume: 19, muted: false });
});

await test('power with Fast TV Start on: standby keeps ECP up, keys are ignored until PowerOn', async () => {
  await setup({ set: [['activeApp', '837']] });
  await ecp('POST', '/keypress/PowerOff');
  let info = await query('/query/device-info', 'deviceInfo');
  assert.deepEqual([info.powerMode, info.isPoweredOn], ['Ready', false]);
  assert.equal((await query('/query/active-app', 'activeApp')).isHome, true);
  assert.equal((await ecp('POST', '/keypress/Home')).status, 202);
  assert.match((await admin('GET', '/__mock/log')).entries.at(-1).note, /ignored in standby/);
  await ecp('POST', '/keypress/PowerOn');
  info = await query('/query/device-info', 'deviceInfo');
  assert.deepEqual([info.powerMode, info.isPoweredOn], ['PowerOn', true]);
  await ecp('POST', '/keypress/Power');
  assert.equal((await state()).power, 'standby', 'Power toggles off');
  await ecp('POST', '/keypress/Power');
  assert.equal((await state()).power, 'on', 'Power toggles on');
  await admin('POST', '/__mock/set?standbyPowerMode=Headless&power=standby');
  assert.equal((await query('/query/device-info', 'deviceInfo')).powerMode, 'Headless');
});

await test('power with Fast TV Start off: deep standby is unreachable until Wake-on-LAN', async () => {
  await setup({ set: [['fastTvStart', 'off']] });
  await ecp('POST', '/keypress/PowerOff');
  await waitFor(async () => (await state()).power === 'deep', 'deep standby');
  assert.equal(await ecpOutcome('GET', '/query/device-info'), 'unreachable');
  const silent = await udpExchange({ port: mock.ssdpPort, datagram: Buffer.from(manifest.ssdp.requests[0].datagram, 'latin1'), waitMs: 300 });
  assert.equal(silent, null, 'no SSDP answer in deep standby');
  await udpSend({ port: mock.wolPort, datagram: R.magicPacket('02:9a:9b:9c:9d:9e') });
  await sleep(100);
  assert.equal((await state()).power, 'deep', 'a magic packet for another MAC does nothing');
  await udpSend({ port: mock.wolPort, datagram: R.magicPacket('02-1A-2B-3C-4D-5E') });
  await waitFor(async () => (await state()).power === 'standby', 'wake to standby');
  assert.equal((await query('/query/device-info', 'deviceInfo')).powerMode, 'Ready');
  await ecp('POST', '/keypress/PowerOn');
  assert.equal((await query('/query/device-info', 'deviceInfo')).isPoweredOn, true);
  const wol = (await admin('GET', '/__mock/log')).entries.filter((x) => x.method === 'WOL');
  assert.deepEqual(wol.map((x) => x.event.woke), [false, true]);
});

await test('deep standby after a delay keeps answering until the delay ends', async () => {
  await setup({ set: [['fastTvStart', 'off'], ['deepStandbyDelayMs', '300']] });
  await ecp('POST', '/keypress/PowerOff');
  assert.equal((await query('/query/device-info', 'deviceInfo')).powerMode, 'Ready');
  await waitFor(async () => (await state()).power === 'deep', 'deep standby after the delay');
});

const LIMITED_MATRIX = [
  ['GET', '/', 'ok', 'ok'],
  ['GET', '/query/device-info', 'ok', 'ok'],
  ['GET', '/query/active-app', 'ok', 'ok'],
  ['GET', '/query/apps', 'limitedMode', 'limitedMode'],
  ['GET', '/query/media-player', 'limitedMode', 'limitedMode'],
  ['GET', '/query/icon/12', 'limitedMode', 'limitedMode'],
  ['GET', '/query/tv-channels', 'limitedMode', 'limitedMode'],
  ['GET', '/query/tv-active-channel', 'limitedMode', 'limitedMode'],
  ['GET', '/query/audio-device', 'limitedMode', 'limitedMode'],
  ['POST', '/keypress/Home', 'limitedMode', 'limitedMode'],
  ['POST', '/keydown/Home', 'limitedMode', 'limitedMode'],
  ['POST', '/keypress/Lit_a', 'limitedMode', 'ok'],
  ['POST', '/launch/837', 'limitedMode', 'ok'],
  ['POST', '/search/browse?keyword=x', 'limitedMode', 'limitedMode'],
];
for (const policy of ['strict', 'roku-doc']) {
  await test(`Limited mode (${policy} policy): endpoint matrix`, async () => {
    await setup({ set: [['mode', 'limited'], ['limitedPolicy', policy]] });
    for (const [method, target, strict, rokuDoc] of LIMITED_MATRIX) {
      assert.equal(await ecpOutcome(method, target), policy === 'strict' ? strict : rokuDoc, `${method} ${target}`);
    }
    assert.equal((await query('/query/device-info', 'deviceInfo')).ecpSettingMode, 'limited');
  });
}

await test('Disabled: every ECP request gets 401, admin still works', async () => {
  await setup({ set: [['mode', 'disabled']] });
  for (const [method, target] of LIMITED_MATRIX) assert.equal(await ecpOutcome(method, target), 'controlDisabled', `${method} ${target}`);
  await admin('POST', '/__mock/set?mode=enabled');
  assert.equal(await ecpOutcome('GET', '/query/apps'), 'ok', 'runtime switch back to Enabled');
});

function fakeRequest(method, target, remoteAddress, host = DEVICE_HOST) {
  const headers = [['Host', host]];
  return { method, target, version: '1.1', headers, get: (n) => headers.find(([k]) => k.toLowerCase() === n)?.[1], body: Buffer.alloc(0), keepAlive: true, remoteAddress };
}
await test('source address: Enabled/Limited answer only the local network, Permissive answers everyone', async () => {
  const roku = mock.roku;
  roku.reset({ profile: 'tv' });
  const cases = [
    ['enabled', '203.0.113.5', 403, 0],
    ['enabled', '192.168.1.20', 200, null],
    ['enabled', '::ffff:10.0.0.7', 200, null],
    ['enabled', 'fe80::1c2d', 200, null],
    ['enabled', 'fd12:3456::1', 200, null],
    ['enabled', '::1', 200, null],
    ['enabled', '100.64.0.1', 403, 0],
    ['limited', '203.0.113.5', 403, 0],
    ['permissive', '203.0.113.5', 200, null],
  ];
  for (const [mode, address, status, bodyLength] of cases) {
    roku.applySettings([['mode', mode]]);
    const res = await roku.handle(fakeRequest('GET', '/query/apps', address));
    assert.equal(res.status, status, `${mode} from ${address}`);
    if (bodyLength !== null) assert.equal(res.body.length, bodyLength, `${mode} from ${address}: empty body`);
  }
  roku.reset({ profile: 'tv' });
});

await test('Host header: names are refused, IP literals and localhost are accepted', async () => {
  await setup();
  assert.equal(await ecpOutcome('GET', '/query/device-info', 'roku.local:8060'), 'forbidden');
  assert.equal(await ecpOutcome('GET', '/query/device-info', 'My-Roku'), 'forbidden');
  assert.equal(await ecpOutcome('GET', '/query/device-info', '192.168.1.134'), 'ok');
  assert.equal(await ecpOutcome('GET', '/query/device-info', '[fe80::1]:8060'), 'ok');
  assert.equal(await ecpOutcome('GET', '/query/device-info', 'localhost:8060'), 'ok');
  await admin('POST', '/__mock/set?allowHostnames=true');
  assert.equal(await ecpOutcome('GET', '/query/device-info', 'roku.local:8060'), 'ok');
});

await test('streaming stick: TV-only keys accepted without effect, no tuner, no inputs', async () => {
  await setup({ profile: 'stick' });
  for (const key of ['VolumeUp', 'PowerOff', 'InputHDMI1', 'ChannelUp']) {
    assert.equal((await ecp('POST', `/keypress/${key}`)).status, 202, key);
    assert.match((await admin('GET', '/__mock/log')).entries.at(-1).note, /streaming player/);
  }
  assert.equal((await state()).power, 'on');
  assert.equal(await ecpOutcome('GET', '/query/tv-channels'), 'notFound');
  assert.equal(await ecpOutcome('GET', '/query/tv-active-channel'), 'notFound');
  assert.equal(await ecpOutcome('GET', '/query/audio-device'), 'notFound');
  assert.equal(await ecpOutcome('POST', '/launch/tvinput.dtv?ch=2.1'), 'notFound');
  const info = await query('/query/device-info', 'deviceInfo');
  assert.deepEqual([info.isTV, info.supportsTVPowerControl, info.supportsAudioVolumeControl], [false, true, true]);
  assert.deepEqual((await query('/query/apps', 'apps')).filter((a) => a.type === 'tvin'), []);
});

await test('keydown and keyup track held keys', async () => {
  await setup();
  await ecp('POST', '/keydown/Right');
  await ecp('POST', '/keydown/Fwd');
  assert.deepEqual((await state()).heldKeys, ['Right', 'Fwd']);
  await ecp('POST', '/keyup/Right');
  assert.deepEqual((await state()).heldKeys, ['Fwd']);
  await ecp('POST', '/keyup/fwd');
  assert.deepEqual((await state()).heldKeys, []);
});

await test('request validation: unknown keys, wrong methods, bad encoding, unknown paths', async () => {
  await setup();
  assert.equal(await ecpOutcome('POST', '/keypress/Teleport'), 'notFound');
  assert.equal(await ecpOutcome('GET', '/keypress/Home'), 'badRequest');
  assert.equal(await ecpOutcome('POST', '/query/apps'), 'badRequest');
  assert.equal(await ecpOutcome('POST', '/keypress/Lit_%E2%82'), 'badRequest');
  assert.equal(await ecpOutcome('POST', '/launch/%E2'), 'badRequest');
  assert.equal(await ecpOutcome('GET', '/query/icon/%ZZ'), 'badRequest');
  assert.equal(await ecpOutcome('GET', '/nothing/here'), 'notFound');
  assert.equal(await ecpOutcome('POST', '/launch/99999'), 'notFound');
  const garbage = await rawHttp({ port, bytes: Buffer.from('HELLO ROKU\r\n\r\n', 'latin1') });
  assert.equal(garbage.status, 400);
  const chunked = await rawHttp({ port, bytes: serializeRequest({ method: 'POST', target: '/keypress/Home', headers: [['Host', DEVICE_HOST], ['Transfer-Encoding', 'chunked']] }) });
  assert.equal(chunked.status, 400);
});

await test('search/browse is accepted and does nothing', async () => {
  await setup();
  const before = await state();
  assert.equal(await ecpOutcome('POST', '/search/browse?keyword=news&type=movie'), 'ok');
  const after = await state();
  assert.deepEqual({ ...after, httpPort: 0 }, { ...before, httpPort: 0 });
  assert.match((await admin('GET', '/__mock/log')).entries.at(-1).note, /removed in Roku OS 12.0/);
});

await test('latency option delays ECP answers but not the admin API', async () => {
  await setup({ set: [['latencyMs', '150']] });
  const start = Date.now();
  await ecp('GET', '/query/device-info');
  assert.ok(Date.now() - start >= 140, `took ${Date.now() - start} ms`);
  const adminStart = Date.now();
  await state();
  assert.ok(Date.now() - adminStart < 140, 'admin is not delayed');
});

await test('keep-alive: pipelined requests are answered in order on one connection', async () => {
  await setup({ set: [['activeApp', '12']] });
  const req = (method, target) => serializeRequest({ method, target, headers: [['Host', DEVICE_HOST], ...(method === 'POST' ? [['Content-Length', '0']] : [])] });
  const [a, b, c] = await rawHttpPipelined({ port, requests: [req('GET', '/query/active-app'), req('POST', '/keypress/Home'), req('GET', '/query/active-app')] });
  assert.equal(R.parseActiveApp(a.body).appId, '12');
  assert.equal(b.status, 202);
  assert.equal(R.parseActiveApp(c.body).isHome, true);
});

await test('HTTP/1.0 without keep-alive: the connection is closed after the answer', async () => {
  await setup();
  const res = await new Promise((resolve, reject) => {
    const socket = net.connect({ port, host: '127.0.0.1' }, () => socket.write(`GET /query/active-app HTTP/1.0\r\nHost: ${DEVICE_HOST}\r\n\r\n`));
    let buf = Buffer.alloc(0);
    socket.on('data', (d) => (buf = Buffer.concat([buf, d])));
    socket.on('end', () => resolve(buf.toString('utf8')));
    socket.on('error', reject);
    setTimeout(() => reject(new Error('connection not closed')), 2000).unref();
  });
  assert.match(res, /^HTTP\/1\.1 200 OK\r\n/);
  assert.match(res, /<app>Roku<\/app>/);
});

await test('admin API: snapshot, validation errors, log clearing, profile reset', async () => {
  await setup();
  const snap = await state();
  assert.equal(snap.profile, 'tv');
  assert.equal(snap.mode, 'enabled');
  assert.equal((await adminCall('POST', '/__mock/set?mode=superuser')).status, 400);
  assert.equal((await adminCall('POST', '/__mock/set?colour=blue')).status, 400);
  assert.equal((await adminCall('POST', '/__mock/set?activeApp=424242')).status, 400);
  assert.equal((await adminCall('POST', '/__mock/set?media=play')).status, 400, 'media needs an active app');
  assert.equal((await adminCall('GET', '/__mock/nope')).status, 404);
  await ecp('POST', '/keypress/Home');
  assert.ok((await admin('GET', '/__mock/log')).entries.length > 0);
  await admin('DELETE', '/__mock/log');
  assert.deepEqual((await admin('GET', '/__mock/log')).entries, []);
  const stick = await admin('POST', '/__mock/reset?profile=stick');
  assert.deepEqual([stick.profile, stick.softwareVersion], ['stick', '15.2.4']);
  await admin('POST', '/__mock/reset?profile=tv');
});

await test('Wake-on-LAN packet parser: SecureOn tail accepted, malformed packets ignored', () => {
  const packet = R.magicPacket('02:1a:2b:3c:4d:5e');
  assert.equal(parseMagicPacket(Buffer.concat([packet, Buffer.from([1, 2, 3, 4, 5, 6])])), '02:1a:2b:3c:4d:5e');
  assert.equal(parseMagicPacket(packet.subarray(0, 101)), null);
  const broken = Buffer.from(packet);
  broken[50] ^= 0xff;
  assert.equal(parseMagicPacket(broken), null);
  assert.throws(() => R.magicPacket('02:1a:2b'));
});

await test('reference XML parser: entity edge cases', () => {
  assert.equal(R.parseXml('<a>&#38;amp; &lt;&#x263A;&gt; &quot;&apos;</a>').text, '&amp; <☺> "\'');
  assert.throws(() => R.parseXml('<a>&#xD800;</a>'), /bad entity/);
  assert.throws(() => R.parseXml('<a b="1"c="2"/>'), /whitespace before an attribute/);
  assert.equal(R.parseXml('<a\tb="x &amp; y"\n/>').attrs.b, 'x & y');
});

await mock.close();
sectionSummary();

// ================================================================== 4. CLI
section('4. CLI (server.mjs)');

function runCli(args, { untilLine, timeoutMs = 5000 } = {}) {
  return new Promise((resolve, reject) => {
    const child = spawn(process.execPath, [path.join(HERE, 'server.mjs'), ...args], { stdio: ['ignore', 'pipe', 'pipe'] });
    let out = '';
    let err = '';
    const timer = setTimeout(() => {
      child.kill();
      reject(new Error(`CLI timed out; stdout: ${out} stderr: ${err}`));
    }, timeoutMs);
    child.stdout.on('data', (d) => {
      out += d;
      const m = untilLine ? untilLine.exec(out) : null;
      if (m) {
        clearTimeout(timer);
        resolve({ child, match: m, out: () => out });
      }
    });
    child.stderr.on('data', (d) => (err += d));
    child.on('exit', (code) => {
      clearTimeout(timer);
      if (!untilLine || !untilLine.exec(out)) resolve({ code, out, err });
    });
  });
}

await test('--help prints usage and exits 0', async () => {
  const { code, out } = await runCli(['--help']);
  assert.equal(code, 0);
  assert.match(out, /Usage: node tools\/mock-tvs\/roku\/server\.mjs/);
});

await test('invalid --mode exits 2 with an error', async () => {
  const { code, err } = await runCli(['--mode', 'superuser', '--port', '0', '--ssdp-port', 'off']);
  assert.equal(code, 2);
  assert.match(err, /mode must be one of/);
});

await test('starts on an ephemeral port, serves ECP and logs requests, stops on SIGTERM', async () => {
  const { child, match, out } = await runCli(['--port', '0', '--ssdp-port', '0', '--profile', 'stick', '--mode', 'limited'], { untilLine: /ECP on http:\/\/127\.0\.0\.1:(\d+)\//, timeoutMs: 8000 });
  try {
    const cliPort = Number(match[1]);
    const res = await rawHttp({ port: cliPort, bytes: serializeRequest({ method: 'GET', target: '/query/device-info', headers: [['Host', DEVICE_HOST]] }) });
    assert.equal(res.status, 200);
    const info = R.parseDeviceInfo(res.body);
    assert.deepEqual([info.isTV, info.ecpSettingMode], [false, 'limited']);
    const refused = await rawHttp({ port: cliPort, bytes: serializeRequest({ method: 'POST', target: '/keypress/Home', headers: [['Host', DEVICE_HOST], ['Content-Length', '0']] }) });
    assert.equal(R.classifyResponse(refused), 'limitedMode');
    await waitFor(async () => /POST \/keypress\/Home -> 403/.test(out()), 'request log line');
  } finally {
    child.kill('SIGTERM');
  }
  await new Promise((resolve) => (child.exitCode !== null ? resolve() : child.on('exit', resolve)));
});
sectionSummary();

// ================================================================== summary
const failed = results.filter((r) => !r.ok);
console.log(`\n${results.length - failed.length}/${results.length} checks passed${failed.length ? `, ${failed.length} failed` : ''}.`);
process.exit(failed.length ? 1 : 0);
