#!/usr/bin/env node
// Generates shared/protocol-fixtures/samsung/*.json. The output is deterministic.
//
//   node tools/mock-tvs/samsung/gen-fixtures.mjs           write the files
//   node tools/mock-tvs/samsung/gen-fixtures.mjs --check   exit 1 when a file differs
//
// The fixture README is written by hand. Device info bodies come from lib/profiles.mjs, so the
// fixtures and the mock cannot drift apart; selftest.mjs runs --check. The key-name lists of the MIT
// sources are read back from the existing keys.json (see its notes for the licences).
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

import { buildMagicPacket, sortKeys } from './lib/generate.mjs';
import { CHANNEL_PATH, ICON_PNG_BASE64, NOT_FOUND_BODY, PROFILES, buildDeviceInfo } from './lib/profiles.mjs';

const CHECK = process.argv.includes('--check');
const OUT = fileURLToPath(new URL('../../../shared/protocol-fixtures/samsung/', import.meta.url));

const outputs = new Map(); // fixture name -> file content
function write(name, obj) {
  outputs.set(name, `${JSON.stringify(obj, null, 2)}\n`);
}

const DOC = 'docs/protocols/samsung.md';
const A = {
  discovery: '2-discovery',
  info: '3-device-info-endpoint',
  url: '41-connection-url-and-port-choice',
  pairing: '42-pairing-token-and-the-allow-prompt',
  liveness: '43-liveness-and-pacing',
  messages: '44-app---tv-messages',
  events: '45-tv---app-events',
  keys: '46-keys',
  rest: '5-rest-application-endpoints',
  power: '6-power',
  errors: '8-errors-timeouts-and-recommended-adapter-behaviour',
};
function head(fixture, kind, summary, status, anchor, sources, notes) {
  const h = { fixture, schemaVersion: 1, kind, summary, status, doc: `${DOC}#${A[anchor]}`, sources };
  if (notes && notes.length) h.notes = notes;
  return h;
}

const TV = '192.168.1.20';
const ADVERTISE = { host: TV, httpPort: 8001, httpsPort: 8002 };
const CLOCK = 1797152400000; // 2026-12-13T09:00:00Z
const NAME = 'Telemote';
const NAME_B64 = Buffer.from(NAME).toString('base64');
const TOKEN = '48213750';
const TOKEN2 = '73920516';
const ID1 = '5dab82a8-7742-46e0-9cca-421c81d8e8a';
const MAC = '02:00:00:12:34:56';
const PAIRED = [{ name: NAME, token: TOKEN }];

function connection(scheme, token) {
  const port = scheme === 'wss' ? 8002 : 8001;
  const query = [['name', NAME_B64]];
  if (token) query.push(['token', token]);
  const qs = query.map(([k, v]) => `${k}=${encodeURIComponent(v)}`).join('&');
  return { scheme, port, path: CHANNEL_PATH, query, url: `${scheme}://{host}:${port}${CHANNEL_PATH}?${qs}` };
}
function mock(profile, extra = {}) {
  return { profile, advertise: ADVERTISE, clockMs: CLOCK, clientIds: [ID1], promptDelayMs: 150, ...extra };
}
const tv = (json, extra = {}) => ({ from: 'tv', json: sortKeys(json), ...extra });
const app = (json, extra = {}) => ({ from: 'app', json: sortKeys(json), ...extra });
const none = (forMs, note) => (note ? { from: 'tv', none: true, forMs, note } : { from: 'tv', none: true, forMs });
function connectFrame({ token, echoToken, extra } = {}) {
  const attributes = { name: NAME_B64 };
  if (echoToken) attributes.token = echoToken;
  const data = { clients: [{ attributes, connectTime: CLOCK, deviceName: NAME_B64, id: ID1, isHost: false }], id: ID1 };
  if (token !== undefined) data.token = token;
  return tv({ data, event: 'ms.channel.connect' }, extra);
}
const key = (cmd, k, extra = {}) => app({ method: 'ms.remote.control', params: { Cmd: cmd, DataOfCmd: k, Option: 'false', TypeOfRemote: 'SendRemoteKey' } }, extra);
const emit = (event, to, data, extra = {}) => app({ method: 'ms.channel.emit', params: data === undefined ? { event, to } : { data, event, to } }, extra);
const b64 = (s) => Buffer.from(s, 'utf8').toString('base64');
const unauthorized = (extra = {}) => tv({ event: 'ms.channel.unauthorized' }, extra);
const timeOut = (extra = {}) => tv({ event: 'ms.channel.timeOut' }, extra);

// ---------------------------------------------------------------------------------------------
// REST: device info per profile
const PRIVATE_FIELDS = ['device.ip', 'device.wifiMac', 'device.ssid', 'device.name', 'device.id', 'device.duid', 'device.udn', 'id', 'name', 'uri'];
function infoCtx(scheme, power) {
  return { host: TV, httpPort: 8001, httpsPort: 8002, scheme, power, mac: MAC, tvName: null };
}
function decodedIsSupport(p) {
  if (!p.tokenAuth) return null;
  return JSON.parse(buildDeviceInfo(p, infoCtx('http', 'on')).isSupport);
}
const infoFixtures = [
  { suffix: '2015-unsupported', profile: '2015', power: 'on', status: 'verified-single', sources: ['ha-fx-2015', 'ha-bridge-enc'],
    summary: '2015 J-series answers the info endpoint but needs encrypted PIN pairing: Telemote marks it unsupported.',
    notes: ['No TokenAuthSupport, no isSupport; msfVersion is present.', 'Unsupported rule (Home Assistant): the fifth character of modelName is H or J.', 'Whether port 8002 exists on 2015 sets is unknown, so no HTTPS exchange is listed.'],
    expect: { isSamsungTv: true, supported: false, unsupportedReason: 'encrypted-pairing', modelYear: 2015, tokenAuth: false, remote: null, powerState: null, frameTV: null, touchPad: null } },
  { suffix: '2016', profile: '2016', power: 'on', status: 'verified-multiple', sources: ['ha-fx-2016', 'stws-conn-url', 'hoang-samsung'],
    summary: '2016 K-series: no TokenAuthSupport and no PowerState, so the remote channel is plain ws on 8001 without a token.',
    notes: ['isSupport is absent on 2016 samples.', 'Wired set: ssid is empty.'],
    expect: { isSamsungTv: true, supported: true, modelYear: 2016, tokenAuth: false, remote: { scheme: 'ws', port: 8001, useToken: false }, powerState: null, frameTV: null, touchPad: null } },
  { suffix: '2017', profile: '2017', power: 'on', status: 'verified-multiple', sources: ['ha-fx-2017', 'hb-ctrl'],
    summary: '2017: TokenAuthSupport "true" (token flow on 8002), isSupport is JSON inside a string, no PowerState.',
    notes: ['isSupport ends with a newline and must be decoded a second time.'],
    expect: { isSamsungTv: true, supported: true, modelYear: 2017, tokenAuth: true, remote: { scheme: 'wss', port: 8002, useToken: true }, powerState: null, frameTV: false, touchPad: true } },
  { suffix: '2020', profile: '2020', power: 'on', status: 'verified-multiple', sources: ['stws-fx-info', 'ha-bridge-power', 'hb-power'],
    summary: '2020+: token flow and PowerState "on".',
    expect: { isSamsungTv: true, supported: true, modelYear: 2020, tokenAuth: true, remote: { scheme: 'wss', port: 8002, useToken: true }, powerState: 'on', frameTV: false, touchPad: true } },
  { suffix: '2020-standby', profile: '2020', power: 'standby', status: 'verified-multiple', sources: ['ha-bridge-power', 'hb-power'],
    summary: 'A 2020+ TV in network standby still answers for a while, with PowerState "standby": treat it as off.',
    notes: ['The mock answers like this for --standby-window ms after KEY_POWER, then stops answering.'],
    expect: { isSamsungTv: true, supported: true, modelYear: 2020, tokenAuth: true, remote: { scheme: 'wss', port: 8002, useToken: true }, powerState: 'standby', frameTV: false, touchPad: true } },
  { suffix: 'frame-2022', profile: 'frame-2022', power: 'on', status: 'verified-single', sources: ['smart-444', 'hb-ctrl'],
    summary: '2022 The Frame: FrameTVSupport "true"; power handling differs (Art Mode).',
    notes: ['A 2025 Frame was reported with PowerState "standby" while in Art Mode ([stws-185]); this sample shows "on".'],
    expect: { isSamsungTv: true, supported: true, modelYear: 2022, tokenAuth: true, remote: { scheme: 'wss', port: 8002, useToken: true }, powerState: 'on', frameTV: true, touchPad: true } },
];
for (const f of infoFixtures) {
  const p = PROFILES[f.profile];
  const exchanges = [{ id: 'info-http', request: { method: 'GET', scheme: 'http', port: 8001, path: '/api/v2/' }, response: { status: 200, json: sortKeys(buildDeviceInfo(p, infoCtx('http', f.power))) } }];
  if (p.https) exchanges.push({ id: 'info-https', request: { method: 'GET', scheme: 'https', port: 8002, path: '/api/v2/' }, response: { status: 200, json: sortKeys(buildDeviceInfo(p, infoCtx('https', f.power))) } });
  write(`rest-device-info-${f.suffix}`, {
    ...head(`rest-device-info-${f.suffix}`, 'rest', f.summary, f.status, 'info', f.sources, f.notes),
    mock: { profile: f.profile, advertise: ADVERTISE, power: f.power },
    exchanges,
    expect: { ...f.expect, wolMac: MAC, isSupport: decodedIsSupport(p), displayName: p.tvName, deviceId: p.uuid, privateFields: PRIVATE_FIELDS },
  });
}

// REST: applications
{
  const p = PROFILES['2020'];
  const yt = p.apps.find((a) => a.appId === '111299001912');
  const status = (running) => ({ id: yt.appId, name: yt.name, running, version: yt.version, visible: running });
  const ytPath = `/api/v2/applications/${yt.appId}`;
  const missing = '/api/v2/applications/3201901017640';
  write('rest-applications', {
    ...head('rest-applications', 'rest', 'App status, launch and close over REST; 404 for an app that is not installed.', 'verified-multiple', 'rest',
      ['stws-rest', 'stws-fx-appstatus', 'hb-ctrl', 'stws-200'],
      ['Bodies of POST/DELETE/PUT replies are not documented anywhere: adapters must check the HTTP status only (the mock answers `true`).',
        'The 404 body shape was reported in [stws-200], not captured.',
        'homebridge polls GET with an 800 ms timeout and allows 10 s for the launch POST.']),
    mock: { profile: '2020', advertise: ADVERTISE },
    exchanges: [
      { id: 'status-installed', request: { method: 'GET', scheme: 'http', port: 8001, path: ytPath }, response: { status: 200, json: status(false) }, evidence: 'V2' },
      { id: 'launch', request: { method: 'POST', scheme: 'http', port: 8001, path: ytPath, headers: { 'Content-Type': 'application/json' }, body: '{}' }, response: { status: 200, json: true }, evidence: 'V2', note: 'Send an empty JSON object: some TVs answer a zero-length POST with a malformed response ([hb-ctrl] L184). Response body [U].' },
      { id: 'status-running', request: { method: 'GET', scheme: 'http', port: 8001, path: ytPath }, response: { status: 200, json: status(true) }, evidence: 'V2' },
      { id: 'close', request: { method: 'DELETE', scheme: 'http', port: 8001, path: ytPath }, response: { status: 200, json: true }, evidence: 'V1', note: 'Response body [U].' },
      { id: 'status-closed', request: { method: 'GET', scheme: 'http', port: 8001, path: ytPath }, response: { status: 200, json: status(false) }, evidence: 'V1' },
      { id: 'status-not-installed', request: { method: 'GET', scheme: 'http', port: 8001, path: missing }, response: { status: 404, json: NOT_FOUND_BODY }, evidence: 'V1' },
      { id: 'launch-not-installed', request: { method: 'POST', scheme: 'http', port: 8001, path: missing, headers: { 'Content-Type': 'application/json' }, body: '{}' }, response: { status: 404, json: NOT_FOUND_BODY }, evidence: 'U' },
    ],
    expect: { installedApps: ['111299001912'], notInstalledApps: ['3201901017640'], adapter: ['Treat HTTP 200 as success and 404 as "not installed"; ignore the body of POST/DELETE/PUT replies.', 'Use GET applications/<id> to probe candidate app ids when ed.installedApp.get is not answered.'] },
  });
}

// ---------------------------------------------------------------------------------------------
// WebSocket sessions
function ws(name, { summary, status, anchor, sources, notes, mockCfg, conn, frames, expect, extra = {} }) {
  write(name, { ...head(name, 'ws-session', summary, status, anchor, sources, notes), mock: mockCfg, connection: conn, frames, expect, ...extra });
}

ws('ws-connect-token-new', {
  summary: 'First connection on 8002 without a token: the TV shows the Allow prompt, the user accepts, ms.channel.connect carries a new token.',
  status: 'verified-multiple', anchor: 'pairing', sources: ['stws-conn-open', 'hb-ws', 'ape-114', 'ha-bridge-auth'],
  notes: ['Real TVs keep the prompt up for about 30 s; wait up to 35 s.', 'Client ids look like UUIDs but were captured with a shortened last group: treat them as opaque strings.'],
  mockCfg: mock('2020', { tokens: [TOKEN] }), conn: connection('wss'),
  frames: [none(20, 'The Allow prompt is on screen; nothing arrives until the user answers.'), connectFrame({ token: TOKEN })],
  expect: { outcome: 'connected', token: { action: 'store', value: TOKEN }, promptShown: true, mockState: { promptsShown: 1, paired: [{ name: NAME, token: TOKEN }] } },
});

ws('ws-connect-token-reuse', {
  summary: 'Reconnect on 8002 with the stored token: no prompt; this capture has no data.token, the token is echoed in the client attributes.',
  status: 'verified-single', anchor: 'pairing', sources: ['ape-114', 'vrachieru-1', 'hb-ws'],
  notes: ['Keep the stored token when data.token is missing.', 'Other TVs may include data.token again (see ws-connect-token-rotated).'],
  mockCfg: mock('2020', { paired: PAIRED }), conn: connection('wss', TOKEN),
  frames: [connectFrame({ echoToken: TOKEN })],
  expect: { outcome: 'connected', token: { action: 'keep', value: TOKEN }, promptShown: false, mockState: { promptsShown: 0 } },
});

ws('ws-connect-token-rotated', {
  summary: 'Reconnect with a stored token, and the TV hands out a different one: persist the new token.',
  status: 'verified-single', anchor: 'pairing', sources: ['ha-bridge-newtoken'],
  notes: ['The echo of the old token in attributes is a modelling choice [M].'],
  mockCfg: mock('2020', { paired: PAIRED, rotateToken: true, tokens: [TOKEN2] }), conn: connection('wss', TOKEN),
  frames: [connectFrame({ token: TOKEN2, echoToken: TOKEN })],
  expect: { outcome: 'connected', token: { action: 'replace', value: TOKEN2 }, promptShown: false, mockState: { paired: [{ name: NAME, token: TOKEN2 }] } },
});

ws('ws-connect-token-numeric', {
  summary: 'The token arrives as a JSON number: store it as the decimal string.',
  status: 'verified-single', anchor: 'pairing', sources: ['stws-fx-connect', 'tox-samsung'],
  mockCfg: mock('2020', { tokens: [TOKEN], tokenType: 'number' }), conn: connection('wss'),
  frames: [none(20), connectFrame({ token: Number(TOKEN) })],
  expect: { outcome: 'connected', token: { action: 'store', value: TOKEN }, promptShown: true },
});

ws('ws-connect-port8001', {
  summary: '2016 set without token support: ws on 8001 with the name only; the prompt is answered and ms.channel.connect has no token.',
  status: 'verified-multiple', anchor: 'url', sources: ['stws-conn-url', 'hoang-samsung', 'tox-samsung', 'ha-fx-2016'],
  notes: ['The TV remembers the client by name; a later connect with the same name gets no prompt.'],
  mockCfg: mock('2016'), conn: connection('ws'),
  frames: [none(20), connectFrame()],
  expect: { outcome: 'connected', token: { action: 'none', value: null }, promptShown: true, mockState: { paired: [{ name: NAME, token: null }] } },
});

ws('ws-connect-pre-events', {
  summary: 'The Frame (2022) sends touchEnable, touchEnable, touchDisable before ms.channel.connect: skip non-terminal events.',
  status: 'verified-multiple', anchor: 'pairing', sources: ['smart-444', 'stws-193', 'stws-events'],
  mockCfg: mock('frame-2022', { paired: PAIRED }), conn: connection('wss', TOKEN),
  frames: [tv({ event: 'ms.remote.touchEnable' }), tv({ event: 'ms.remote.touchEnable' }), tv({ event: 'ms.remote.touchDisable' }), connectFrame({ echoToken: TOKEN })],
  expect: { outcome: 'connected', token: { action: 'keep', value: TOKEN }, promptShown: false, adapter: ['Clients that stop at the first non-connect event fail on this TV.'] },
});

ws('ws-connect-pre-event-flood', {
  summary: 'Forty non-terminal events and no terminal one: give up after 32 instead of waiting forever.',
  status: 'modelled', anchor: 'pairing', sources: ['smart-444'],
  notes: ['The cap of 32 is Telemote\'s choice, not TV behaviour.'],
  mockCfg: mock('2020', { preEvents: Array.from({ length: 40 }, () => 'ms.remote.touchEnable'), prompt: 'silent' }), conn: connection('wss'),
  frames: [tv({ event: 'ms.remote.touchEnable' }, { repeat: 40 })],
  expect: { outcome: 'failed', reason: 'too-many-events-before-connect', adapter: ['Close the socket after the 32nd non-terminal event and report an unexpected response.'] },
});

ws('ws-unauthorized-deny', {
  summary: 'The user chooses Deny on the Allow prompt: ms.channel.unauthorized.',
  status: 'verified-multiple', anchor: 'pairing', sources: ['stws-conn-open', 'hb-changelog', 'ape-114'],
  mockCfg: mock('2020', { prompt: 'deny' }), conn: connection('wss'),
  frames: [none(20), unauthorized()],
  expect: { outcome: 'denied', token: { action: 'none', value: null }, promptShown: true, mockState: { denied: [NAME] }, adapter: ['Stop retrying; show how to allow the device again (Device Connection Manager).'] },
});

ws('ws-unauthorized-remembered', {
  summary: 'The TV remembers an earlier Deny: ms.channel.unauthorized at once, without a prompt.',
  status: 'verified-multiple', anchor: 'pairing', sources: ['hb-changelog', 'stws-conn-open', 'samsung-manual-dcm'],
  mockCfg: mock('2020', { denied: [NAME] }), conn: connection('wss'),
  frames: [unauthorized()],
  expect: { outcome: 'denied', token: { action: 'none', value: null }, promptShown: false, adapter: ['Do not loop: the user must allow or delete the entry under Settings > General > External Device Manager > Device Connection Manager.'] },
});

ws('ws-unauthorized-port8001', {
  summary: 'The Frame (2022) refuses the plain ws channel on 8001 with ms.channel.unauthorized.',
  status: 'verified-single', anchor: 'url', sources: ['smart-444'],
  mockCfg: mock('frame-2022'), conn: connection('ws'),
  frames: [unauthorized()],
  expect: { outcome: 'denied', token: { action: 'none', value: null }, promptShown: false, adapter: ['On 8001 this means the port refuses remote control: when TokenAuthSupport is "true", use wss on 8002.'] },
});

ws('ws-timeout-prompt', {
  summary: 'Nobody answers the Allow prompt: ms.channel.timeOut after about 30 s (shortened in the mock).',
  status: 'verified-multiple', anchor: 'pairing', sources: ['oh-readme-56', 'hoang-samsung', 'ha-bridge-auth'],
  notes: ['Real timing about 30 s; the mock uses promptTimeoutMs 300.'],
  mockCfg: mock('2020', { prompt: 'timeout', promptTimeoutMs: 300 }), conn: connection('wss'),
  frames: [none(100), timeOut()],
  expect: { outcome: 'prompt-timeout', token: { action: 'none', value: null }, promptShown: true, adapter: ['Offer to try again.'] },
});

ws('ws-timeout-instant', {
  summary: 'Instant ms.channel.timeOut without a prompt: phone in another subnet/VLAN, TV asleep, or blocked firmware.',
  status: 'verified-multiple', anchor: 'pairing', sources: ['smart-444', 'samstream-38', 'stws-184', 'ha-bridge-asleep'],
  mockCfg: mock('2020', { prompt: 'timeout', promptTimeoutMs: 0 }), conn: connection('wss'),
  frames: [timeOut()],
  expect: { outcome: 'prompt-timeout', instant: true, token: { action: 'none', value: null }, promptShown: false, adapter: ['A timeout in under 2 s means no prompt was shown: show the same-subnet troubleshooting text.'] },
});

ws('ws-closed-before-connect', {
  summary: 'The TV closes the connection right after the upgrade, without any event.',
  status: 'verified-single', anchor: 'pairing', sources: ['ha-bridge-denied'],
  notes: ['The mock ends the TCP connection without a close frame (abnormal closure, 1006).'],
  mockCfg: mock('2020', { prompt: 'close' }), conn: connection('wss'),
  frames: [{ from: 'tv', eof: true }],
  expect: { outcome: 'closed-before-connect', token: { action: 'none', value: null }, adapter: ['Show the "access denied? check the Device Connection Manager" guidance.'] },
});

ws('ws-keys', {
  summary: 'Key presses: Click, a held key (Press, Release) and a digit sequence. The TV sends nothing back.',
  status: 'verified-multiple', anchor: 'messages', sources: ['stws-remote-keys', 'hb-ws', 'tox-helpers', 'oh-wsremote', 'oh-readme-delay'],
  notes: ['`minGapMs` is the pacing the adapter must keep before that frame (macros and digit sequences: at least 300 ms).', '`delayMs` is how long the harness waits before sending the frame (here: holding a key).'],
  mockCfg: mock('2020', { paired: PAIRED }), conn: connection('wss', TOKEN),
  frames: [
    connectFrame({ echoToken: TOKEN }),
    key('Click', 'KEY_VOLUP'),
    key('Click', 'KEY_VOLUP'),
    key('Press', 'KEY_RIGHT'),
    key('Release', 'KEY_RIGHT', { delayMs: 300 }),
    key('Click', 'KEY_1', { minGapMs: 300 }),
    key('Click', 'KEY_0', { minGapMs: 300 }),
    key('Click', 'KEY_1', { minGapMs: 300 }),
    key('Click', 'KEY_ENTER', { minGapMs: 300 }),
    none(100, 'Keys are not acknowledged.'),
  ],
  expect: {
    outcome: 'connected',
    mockState: { keys: [
      { cmd: 'Click', key: 'KEY_VOLUP' }, { cmd: 'Click', key: 'KEY_VOLUP' }, { cmd: 'Press', key: 'KEY_RIGHT' }, { cmd: 'Release', key: 'KEY_RIGHT' },
      { cmd: 'Click', key: 'KEY_1' }, { cmd: 'Click', key: 'KEY_0' }, { cmd: 'Click', key: 'KEY_1' }, { cmd: 'Click', key: 'KEY_ENTER' },
    ] },
  },
});

ws('ws-key-source', {
  summary: 'The Source key (#27) on a 2016 set over 8001: one KEY_SOURCE click, like the remote\'s Source button. The TV sends nothing back.',
  status: 'verified-multiple', anchor: 'keys', sources: ['stws-remote-keys', 'hoang-samsung', 'ha-community-src', 'samsung-src-2018', 'samsung-src-new', 'samsung-src-cycle'],
  notes: [
    'The adapter sends KEY_SOURCE alone, the same way on every supported year (2016 on). What the TV shows varies by set (docs §4.6): the source list, Connected Devices on the newer home screen, or the next input.',
    'No local API lists or selects inputs (SmartThings is cloud only), so the adapter reports no input list.',
  ],
  mockCfg: mock('2016', { paired: [{ name: NAME, token: null }] }), conn: connection('ws'),
  frames: [
    connectFrame(),
    key('Click', 'KEY_SOURCE'),
    none(100, 'Keys are not acknowledged.'),
  ],
  expect: { outcome: 'connected', token: { action: 'none', value: null }, promptShown: false, mockState: { keys: [{ cmd: 'Click', key: 'KEY_SOURCE' }] } },
});

const textCases = ['Hello', 'Hello world', 'İstanbul’da kahve', 'مرحبا بالعالم', 'Señal ñandú', '📺 TV', ''].map((text) => ({ text, base64: b64(text) }));
const inputString = (text) => app({ method: 'ms.remote.control', params: { Cmd: b64(text), DataOfCmd: 'base64', TypeOfRemote: 'SendInputString' } });
ws('ws-text-input', {
  summary: 'Keyboard: the TV announces a focused field, the app sends the textReceived broadcast, then full-text SendInputString messages and SendInputEnd.',
  status: 'verified-multiple', anchor: 'messages', sources: ['stws-remote-text', 'hoang-samsung', 'smart-ws-text', 'oh-wsremote', 'stws-events'],
  notes: ['SendInputString replaces the whole field, so live typing resends the full text ([hoang-samsung]).',
    'imeUpdate carries the current field text as base64 ([oh-wsremote]); the mock sends it when the field starts with text.',
    'ms.remote.imeEnd right after SendInputEnd is a modelling choice [M].',
    '`encodingCases` lists UTF-8 base64 values for encoder unit tests (Turkish, Arabic, Spanish, emoji, empty).'],
  mockCfg: mock('2020', { paired: PAIRED }), conn: connection('wss', TOKEN),
  frames: [
    connectFrame({ echoToken: TOKEN }),
    tv({ event: 'ms.remote.imeStart', from: 'host' }, { via: { method: 'POST', path: '/__mock/ime', body: { action: 'start', text: 'Hel' } } }),
    tv({ data: b64('Hel'), event: 'ms.remote.imeUpdate', from: 'host' }, { evidence: 'V1' }),
    emit('custom.remote.textReceived', 'broadcast'),
    inputString('Hello'),
    inputString('Hello world'),
    app({ method: 'ms.remote.control', params: { TypeOfRemote: 'SendInputEnd' } }),
    tv({ event: 'ms.remote.imeEnd', from: 'host' }, { evidence: 'M' }),
  ],
  expect: {
    outcome: 'connected',
    mockState: { textReceived: 1, texts: [{ text: 'Hello', ignored: false }, { text: 'Hello world', ignored: false }, { end: true, ignored: false }], ime: { active: false, ended: true, text: 'Hello world' } },
    adapter: ['Offer the keyboard only between ms.remote.imeStart and ms.remote.imeEnd.', 'Send custom.remote.textReceived once per keyboard session, before the first text.'],
  },
  extra: { encodingCases: textCases },
});

const move = (x, y) => app({ method: 'ms.remote.control', params: { Cmd: 'Move', Position: { Time: '0', x, y }, TypeOfRemote: 'ProcessMouseDevice' } });
ws('ws-pointer', {
  summary: 'Touchpad: pointer moves and a left click while the TV reports ms.remote.touchEnable.',
  status: 'verified-multiple', anchor: 'messages', sources: ['stws-remote-mouse', 'oh-wsremote', 'stws-events'],
  notes: ['x and y are relative moves; Time is the string "0" in every reference.'],
  mockCfg: mock('2020', { paired: PAIRED }), conn: connection('wss', TOKEN),
  frames: [
    connectFrame({ echoToken: TOKEN }),
    tv({ event: 'ms.remote.touchEnable' }, { via: { method: 'POST', path: '/__mock/touch', body: { enabled: true } } }),
    move(10, -5),
    move(-3, 7),
    app({ method: 'ms.remote.control', params: { Cmd: 'LeftClick', TypeOfRemote: 'ProcessMouseDevice' } }),
    none(100),
    tv({ event: 'ms.remote.touchDisable' }, { via: { method: 'POST', path: '/__mock/touch', body: { enabled: false } } }),
  ],
  expect: { outcome: 'connected', mockState: { mouse: [{ cmd: 'Move', x: 10, y: -5, ignored: false }, { cmd: 'Move', x: -3, y: 7, ignored: false }, { cmd: 'LeftClick', ignored: false }] }, adapter: ['Show the touchpad only while touch is enabled.'] },
});

const appEntry = (a) => ({ appId: a.appId, app_type: a.appType, icon: a.iconPath, is_lock: 0, name: a.name });
ws('ws-app-list', {
  summary: 'App list over the channel (2017 set): ed.installedApp.get and its reply.',
  status: 'verified-multiple', anchor: 'messages', sources: ['stws-remote-emit', 'tox-helpers', 'hb-ws', 'ha-mp', 'stws-fx-apps', 'ha-fx-apps'],
  notes: ['app_type 2 = web app (launch with DEEP_LINK), 4 = native (NATIVE_LAUNCH).', 'App ids are real store ids (identifiers); names and versions are sample values.'],
  mockCfg: mock('2017', { paired: PAIRED }), conn: connection('wss', TOKEN),
  frames: [
    connectFrame({ echoToken: TOKEN }),
    emit('ed.installedApp.get', 'host'),
    tv({ data: { data: PROFILES['2017'].apps.map(appEntry) }, event: 'ed.installedApp.get', from: 'host' }),
  ],
  expect: { outcome: 'connected', apps: PROFILES['2017'].apps.map((a) => ({ appId: a.appId, name: a.name, launchType: a.appType === 4 ? 'NATIVE_LAUNCH' : 'DEEP_LINK' })) },
});

ws('ws-app-list-ignored', {
  summary: 'Many 2020+ TVs never answer ed.installedApp.get: time out and fall back to REST probes of known app ids.',
  status: 'verified-multiple', anchor: 'messages', sources: ['stws-23', 'oh-readme-apps', 'ha-mp'],
  notes: ['Real timeout: 4 s; the mock check waits 300 ms.'],
  mockCfg: mock('2020', { paired: PAIRED }), conn: connection('wss', TOKEN),
  frames: [connectFrame({ echoToken: TOKEN }), emit('ed.installedApp.get', 'host'), none(300, 'No reply.')],
  expect: { outcome: 'connected', apps: null, adapter: ['After 4 s without a reply, probe candidate ids from remote config with GET /api/v2/applications/<id> (see rest-applications).'] },
});

const ytIcon = PROFILES['2017'].apps[0].iconPath;
ws('ws-app-icon', {
  summary: 'App icon: ed.apps.icon with the icon path from the app list; the reply carries the PNG as base64.',
  status: 'verified-multiple', anchor: 'messages', sources: ['tox-helpers', 'hoang-samsung'],
  notes: ['Request shape [V2], reply shape [V1]. Match replies by iconPath. The mock serves a 1x1 PNG.'],
  mockCfg: mock('2017', { paired: PAIRED }), conn: connection('wss', TOKEN),
  frames: [
    connectFrame({ echoToken: TOKEN }),
    emit('ed.apps.icon', 'host', { iconPath: ytIcon }),
    tv({ data: { iconPath: ytIcon, imageBase64: ICON_PNG_BASE64 }, event: 'ed.apps.icon', from: 'host' }, { evidence: 'V1' }),
  ],
  expect: { outcome: 'connected', icon: { iconPath: ytIcon, mimeType: 'image/png' } },
});

const launch = (appId, actionType, metaTag) => emit('ed.apps.launch', 'host', { action_type: actionType, appId, metaTag });
const launchAck = (code, extra = {}) => tv({ data: code, event: 'ed.apps.launch', from: 'host' }, extra);
ws('ws-app-launch', {
  summary: 'Launch a web app (DEEP_LINK) and the browser with a URL (NATIVE_LAUNCH); the TV acknowledges with data 200.',
  status: 'verified-multiple', anchor: 'messages', sources: ['stws-remote-emit', 'stws-remote-browser', 'tox-helpers', 'hoang-samsung', 'oh-wsremote', 'stws-fx-launch'],
  notes: ['TVs newer than 2016 may open the browser but ignore the URL ([oh-readme-url]).'],
  mockCfg: mock('2017', { paired: PAIRED }), conn: connection('wss', TOKEN),
  frames: [
    connectFrame({ echoToken: TOKEN }),
    launch('111299001912', 'DEEP_LINK', ''),
    launchAck(200),
    launch('org.tizen.browser', 'NATIVE_LAUNCH', 'https://example.com/'),
    launchAck(200),
  ],
  expect: { outcome: 'connected', mockState: { launches: [{ appId: '111299001912', via: 'channel', actionType: 'DEEP_LINK', metaTag: '', ok: true }, { appId: 'org.tizen.browser', via: 'channel', actionType: 'NATIVE_LAUNCH', metaTag: 'https://example.com/', ok: true }] } },
});

ws('ws-app-launch-unknown', {
  summary: 'Launch of an app that is not installed. The failure reply is unverified; the mock answers data 404.',
  status: 'modelled', anchor: 'messages', sources: ['oh-wsremote'],
  notes: ['openHAB treats any data other than "200" as failure; the real failure shape is unknown.'],
  mockCfg: mock('2017', { paired: PAIRED }), conn: connection('wss', TOKEN),
  frames: [connectFrame({ echoToken: TOKEN }), launch('3201901017640', 'DEEP_LINK', ''), launchAck(404, { evidence: 'M' })],
  expect: { outcome: 'connected', launch: { ok: false }, adapter: ['Report "app not available" with an error haptic; do not retry.'] },
});

ws('ws-app-launch-no-ack', {
  summary: 'Newer TVs may not acknowledge ed.apps.launch: report the launch as sent after 3 s.',
  status: 'verified-single', anchor: 'messages', sources: ['oh-wsremote'],
  notes: ['Real timeout: 3 s; the mock check waits 300 ms.'],
  mockCfg: mock('frame-2022', { paired: PAIRED }), conn: connection('wss', TOKEN),
  frames: [
    tv({ event: 'ms.remote.touchEnable' }), tv({ event: 'ms.remote.touchEnable' }), tv({ event: 'ms.remote.touchDisable' }),
    connectFrame({ echoToken: TOKEN }),
    launch('111299001912', 'DEEP_LINK', ''),
    none(300, 'No acknowledgement.'),
  ],
  expect: { outcome: 'connected', launch: { ok: null, assumeSentAfterMs: 3000 }, mockState: { launches: [{ appId: '111299001912', ok: true }] } },
});

ws('ws-error-unknown-method', {
  summary: 'An unknown method is answered with ms.error "unrecognized method value : <method>".',
  status: 'verified-multiple', anchor: 'messages', sources: ['stws-fx-error', 'ha-bridge-pin', 'ape-114'],
  mockCfg: mock('2020', { paired: PAIRED }), conn: connection('wss', TOKEN),
  frames: [
    connectFrame({ echoToken: TOKEN }),
    app({ method: 'ms.remote.sendKey', params: { DataOfCmd: 'KEY_HOME' } }),
    tv({ data: { message: 'unrecognized method value : ms.remote.sendKey' }, event: 'ms.error' }),
  ],
  expect: { outcome: 'connected', error: { message: 'unrecognized method value : ms.remote.sendKey' }, adapter: ['Log the error (redacted) and keep the session.'] },
});

ws('ws-error-encrypted-tv', {
  summary: 'Pre-Tizen pairing needed: the channel connects, but every ms.remote.control gets ms.error.',
  status: 'verified-multiple', anchor: 'messages', sources: ['stws-conn-msg', 'ha-bridge-pin', 'ape-114'],
  notes: ['The same error was captured from a Frame on port 8001 ([ape-114], 2021): when TokenAuthSupport is "true", retry on 8002 before marking the TV unsupported.'],
  mockCfg: mock('2015'), conn: connection('ws'),
  frames: [
    connectFrame(),
    key('Click', 'KEY_VOLUP'),
    tv({ data: { message: 'unrecognized method value : ms.remote.control' }, event: 'ms.error' }),
  ],
  expect: { outcome: 'unsupported', reason: 'encrypted-pairing', adapter: ['Mark the TV unsupported and say so in the UI; do not show remote controls.'] },
});

ws('ws-ping', {
  summary: 'The TV pings the client and expects a pong with the same payload; it does not answer the client\'s own pings.',
  status: 'verified-single', anchor: 'liveness', sources: ['smart-ws-ping', 'hb-ws'],
  notes: ['Ping interval and payload are unknown [U]; the mock pings every pingIntervalMs with a 4-byte counter.', 'Do not depend on client pings, and run no silence watchdog either: a TV may send nothing for a long time (docs §4.3, #21).'],
  mockCfg: mock('2020', { paired: PAIRED, pingIntervalMs: 1000 }), conn: connection('wss', TOKEN),
  frames: [
    connectFrame({ echoToken: TOKEN }),
    { from: 'tv', ping: '00000001', evidence: 'M' },
    { from: 'app', pong: '00000001' },
    { from: 'app', ping: '6170702d70696e67' },
    none(300, 'No pong for the client\'s ping.'),
  ],
  expect: { outcome: 'connected', mockState: { pongs: ['00000001'], clientPings: 1 } },
});

ws('ws-unsolicited-events', {
  summary: 'Events the TV may send at any time; the adapter ignores (or uses) them and the session keeps working.',
  status: 'verified-multiple', anchor: 'events', sources: ['stws-events', 'oh-wsremote', 'stws-fx-eden', 'stws-fx-ready'],
  notes: ['Per-frame evidence: ed.edenTV.update [V2], ms.voiceApp.hide [V1], ms.channel.ready [V1], clientConnect/clientDisconnect payload [U], unknown event [M].', 'ed.edenTV.update means the installed apps changed: refresh the app list.'],
  mockCfg: mock('2020', { paired: PAIRED }), conn: connection('wss', TOKEN),
  frames: [
    connectFrame({ echoToken: TOKEN }),
    tv({ data: { update_type: 'ed.edenApp.update' }, event: 'ed.edenTV.update' }, { via: 'inject', evidence: 'V2' }),
    tv({ event: 'ms.voiceApp.hide' }, { via: 'inject', evidence: 'V1' }),
    tv({ data: {}, event: 'ms.channel.ready' }, { via: 'inject', evidence: 'V1' }),
    tv({ data: { attributes: { name: b64('Smart View') }, connectTime: CLOCK + 5000, deviceName: b64('Smart View'), id: '42b7fac5-4bed-4e2f-8b74-772adbdb5b8', isHost: false }, event: 'ms.channel.clientConnect' }, { via: 'inject', evidence: 'U' }),
    tv({ data: { attributes: { name: b64('Smart View') }, connectTime: CLOCK + 5000, deviceName: b64('Smart View'), id: '42b7fac5-4bed-4e2f-8b74-772adbdb5b8', isHost: false }, event: 'ms.channel.clientDisconnect' }, { via: 'inject', evidence: 'U' }),
    tv({ event: 'ms.remote.touchDisable' }, { via: 'inject', evidence: 'V2' }),
    tv({ data: { anything: [1, 2, 3] }, event: 'ms.example.futureEvent', from: 'host' }, { via: 'inject', evidence: 'M' }),
    key('Click', 'KEY_HOME'),
    none(100),
  ],
  expect: { outcome: 'connected', mockState: { keys: [{ cmd: 'Click', key: 'KEY_HOME' }] }, adapter: ['Unknown events are logged (redacted) and ignored.'] },
});

ws('ws-power-off', {
  summary: 'KEY_POWER switches the TV off: the socket drops without a close frame, and the info endpoint then reports PowerState "standby" for a while.',
  status: 'verified-multiple', anchor: 'power', sources: ['ha-bridge-frame', 'hb-ctrl', 'hb-power'],
  notes: ['How the socket ends is unverified; the mock ends TCP without a close frame [M].'],
  mockCfg: mock('2020', { paired: PAIRED, powerOffDelayMs: 50, standbyWindowMs: 5000 }), conn: connection('wss', TOKEN),
  frames: [connectFrame({ echoToken: TOKEN }), key('Click', 'KEY_POWER'), { from: 'tv', eof: true, evidence: 'M' }],
  expect: { outcome: 'tv-off', followUp: 'rest-device-info-2020-standby', mockState: { power: 'standby' }, adapter: ['Do not reconnect in a loop after a power-off you sent; show the TV as off.'] },
});

ws('ws-power-on-network-standby', {
  summary: 'While the TV is in network standby (port 8001 still answers), KEY_POWER over the channel switches it on.',
  status: 'verified-single', anchor: 'power', sources: ['hb-ctrl'],
  mockCfg: mock('2020', { paired: PAIRED, power: 'standby', standbyWindowMs: 60000 }), conn: connection('wss', TOKEN),
  frames: [connectFrame({ echoToken: TOKEN }), key('Click', 'KEY_POWER'), none(100)],
  expect: { outcome: 'connected', mockState: { power: 'on' }, adapter: ['Otherwise use Wake-on-LAN (wol-magic-packet).'] },
});

ws('ws-power-frame', {
  summary: 'The Frame: a KEY_POWER click toggles Art Mode; holding KEY_POWER (Press, wait, Release) switches the TV off.',
  status: 'verified-multiple', anchor: 'power', sources: ['hb-ctrl', 'ha-bridge-frame'],
  notes: ['References hold 3.5 s (homebridge) or send 40 Press messages 100 ms apart (Home Assistant); the mock threshold is frameHoldMs (300 here).', 'Newer Frame firmware may ignore the long press ([oh-readme-ipc], [hb-changelog]).'],
  mockCfg: mock('frame-2022', { paired: PAIRED, frameHoldMs: 300, powerOffDelayMs: 50, standbyWindowMs: 5000 }), conn: connection('wss', TOKEN),
  frames: [
    tv({ event: 'ms.remote.touchEnable' }), tv({ event: 'ms.remote.touchEnable' }), tv({ event: 'ms.remote.touchDisable' }),
    connectFrame({ echoToken: TOKEN }),
    key('Click', 'KEY_POWER'),
    none(100),
    { from: 'mock', expectState: { power: 'on', artMode: true } },
    key('Press', 'KEY_POWER'),
    key('Release', 'KEY_POWER', { delayMs: 600 }),
    { from: 'tv', eof: true, evidence: 'M' },
  ],
  expect: { outcome: 'tv-off', mockState: { power: 'standby', artMode: false } },
});

// ---------------------------------------------------------------------------------------------
// keys.json
// The MIT key-name lists (tox-keys: samsung-tv-control, kd-keymap: samsungctl) as recorded in the
// `lists` fields of keys.json. They were extracted from the pinned sources once; edit them there.
const previousKeys = JSON.parse(fs.readFileSync(path.join(OUT, 'keys.json'), 'utf8')).keys;
const toxKeys = new Set(previousKeys.filter((k) => k.lists.includes('tox-keys')).map((k) => k.key));
const kdKeys = new Set(previousKeys.filter((k) => k.lists.includes('kd-keymap')).map((k) => k.key));
const DIGITS = Array.from({ length: 10 }, (_, i) => `KEY_${i}`);
const USE = {
  'stws-remote-keys': ['KEY_BLUE', 'KEY_CHDOWN', 'KEY_CHUP', 'KEY_CH_LIST', 'KEY_DOWN', 'KEY_ENTER', 'KEY_GREEN', 'KEY_GUIDE', 'KEY_HOME', 'KEY_INFO', 'KEY_LEFT', 'KEY_MENU', 'KEY_MUTE', 'KEY_POWER', 'KEY_RED', 'KEY_RETURN', 'KEY_RIGHT', 'KEY_SOURCE', 'KEY_TOOLS', 'KEY_UP', 'KEY_VOLDOWN', 'KEY_VOLUP', 'KEY_YELLOW'],
  'hb-remote-defaults': ['KEY_DOWN', 'KEY_ENTER', 'KEY_FF', 'KEY_INFO', 'KEY_LEFT', 'KEY_PLAY_BACK', 'KEY_RETURN', 'KEY_REWIND', 'KEY_RIGHT', 'KEY_UP'],
  'hb-keys': ['KEY_PLAY_BACK'],
  'hb-ctrl': ['KEY_ENTER', 'KEY_POWER', ...DIGITS],
  'ha-mp': ['KEY_CHDOWN', 'KEY_CHUP', 'KEY_ENTER', 'KEY_HDMI', 'KEY_MUTE', 'KEY_PAUSE', 'KEY_PLAY', 'KEY_TV', 'KEY_VOLDOWN', 'KEY_VOLUP', ...DIGITS],
  'ha-bridge-frame': ['KEY_POWER'],
  'hoang-samsung': ['KEY_CAPTION', 'KEY_CHDOWN', 'KEY_CHUP', 'KEY_DEL', 'KEY_DOWN', 'KEY_ENTER', 'KEY_FF', 'KEY_GUIDE', 'KEY_HOME', 'KEY_INFO', 'KEY_LEFT', 'KEY_MENU', 'KEY_MUTE', 'KEY_PAUSE', 'KEY_PLAY', 'KEY_POWER', 'KEY_RETURN', 'KEY_REWIND', 'KEY_RIGHT', 'KEY_SOURCE', 'KEY_STOP', 'KEY_TV', 'KEY_UP', 'KEY_VOLDOWN', 'KEY_VOLUP', ...DIGITS],
  'oh-readme-delay': ['KEY_MENU', 'KEY_DOWN', 'KEY_ENTER', 'KEY_EXIT', 'KEY_POWER', 'KEY_RETURN'],
  'oh-readme-orientation': ['KEY_MULTI_VIEW', 'KEY_HOME'],
};
const PROJECT = (src) => src.split('-')[0]; // stws, hb, ha, hoang, oh
const neverSend = (k) => k === 'KEY_FACTORY' || k.startsWith('KEY_AUTO_ARC_') || /^KEY_EXT\d+$/.test(k) || k === 'KEY_ID_INPUT' || k === 'KEY_ID_SETUP' || k === 'KEY_RESERVED1';
const allNames = new Set([...toxKeys, ...kdKeys, ...Object.values(USE).flat()]);
const keyList = [...allNames].sort((a, b) => a.localeCompare(b, 'en', { numeric: true })).map((k) => {
  const usedBy = Object.entries(USE).filter(([, keys]) => keys.includes(k)).map(([src]) => src);
  const projects = new Set(usedBy.map(PROJECT));
  const lists = [toxKeys.has(k) ? 'tox-keys' : null, kdKeys.has(k) ? 'kd-keymap' : null].filter(Boolean);
  const entry = { key: k, lists, tizenUse: usedBy, evidence: neverSend(k) ? 'never-send' : projects.size >= 2 ? 'V2' : projects.size === 1 ? 'V1' : 'list-only' };
  if (k === 'KEY_FACTORY') entry.note = 'Opens a service menu; samsungtvws exposes it, Telemote must never send it.';
  else if (neverSend(k)) entry.note = 'Factory, test or extension code from older models; never send.';
  if (k === 'KEY_POWEROFF') entry.note = 'Used by Home Assistant only for legacy and encrypted models; effect on Tizen unverified.';
  if (k === 'KEY_DEL') entry.note = 'Mapped from the Android DEL key code in [hoang-samsung]; not in the MIT key lists.';
  if (k === 'KEY_PLAY_BACK') entry.note = 'homebridge default for play/pause toggle; not in the MIT key lists.';
  if (k === 'KEY_BLUE') entry.note = 'samsungtvws name for the blue key; the MIT lists use KEY_CYAN.';
  if (k === 'KEY_MULTI_VIEW') entry.note = 'openHAB holds it for 4 s to rotate The Frame on its rotating mount (2023 and older; 2024+ use KEY_HOME); what a short press does is unverified.';
  return entry;
});
const canonical = [
  ['up', 'KEY_UP'], ['down', 'KEY_DOWN'], ['left', 'KEY_LEFT'], ['right', 'KEY_RIGHT'], ['ok', 'KEY_ENTER'], ['back', 'KEY_RETURN'],
  ['exit', 'KEY_EXIT'], ['home', 'KEY_HOME'], ['menu', 'KEY_MENU'], ['options', 'KEY_TOOLS'], ['info', 'KEY_INFO'], ['guide', 'KEY_GUIDE'],
  ['source', 'KEY_SOURCE'], ['volumeUp', 'KEY_VOLUP'], ['volumeDown', 'KEY_VOLDOWN'], ['mute', 'KEY_MUTE'], ['channelUp', 'KEY_CHUP'],
  ['channelDown', 'KEY_CHDOWN'], ['channelList', 'KEY_CH_LIST'], ['previousChannel', 'KEY_PRECH'],
  ...DIGITS.map((k, i) => [`digit${i}`, k]),
  ['power', 'KEY_POWER'], ['play', 'KEY_PLAY'], ['pause', 'KEY_PAUSE'], ['playPause', 'KEY_PLAY_BACK'], ['stop', 'KEY_STOP'],
  ['rewind', 'KEY_REWIND'], ['fastForward', 'KEY_FF'], ['record', 'KEY_REC'], ['red', 'KEY_RED'], ['green', 'KEY_GREEN'],
  ['yellow', 'KEY_YELLOW'], ['blue', 'KEY_CYAN', ['KEY_BLUE']], ['captions', 'KEY_CAPTION'], ['tv', 'KEY_TV'], ['hdmi', 'KEY_HDMI'],
  ['hdmi1', 'KEY_HDMI1'], ['hdmi2', 'KEY_HDMI2'], ['hdmi3', 'KEY_HDMI3'], ['hdmi4', 'KEY_HDMI4'], ['ambient', 'KEY_AMBIENT'], ['multiView', 'KEY_MULTI_VIEW'],
].map(([remoteKey, k, alternatives]) => {
  const entry = keyList.find((e) => e.key === k);
  const out = { remoteKey, key: k, evidence: entry.evidence, sources: entry.tizenUse.length ? entry.tizenUse : entry.lists };
  if (alternatives) out.alternatives = alternatives;
  if (remoteKey === 'blue') { out.evidence = 'U'; out.note = 'Which of KEY_CYAN and KEY_BLUE a Tizen TV accepts is unverified.'; }
  if (remoteKey === 'playPause') out.note = '[hoang-samsung] alternates KEY_PLAY and KEY_PAUSE instead because it found no toggle.';
  if (remoteKey === 'hdmi') out.note = 'Cycles inputs; direct input selection is reliable only through IP Remote (docs §6).';
  if (remoteKey === 'multiView') { out.evidence = 'U'; out.note = 'The only Tizen-era use is a 4 s hold that rotates The Frame ([oh-readme-orientation]); a Multi View press is unverified.'; }
  return out;
});
write('keys', {
  ...head('keys', 'keys', 'Key names for ms.remote.control: the canonical RemoteKey mapping and the complete name list with per-key evidence.', 'verified-multiple', 'keys',
    ['tox-keys', 'kd-keymap', 'stws-remote-keys', 'hb-remote-defaults', 'hb-keys', 'hb-ctrl', 'ha-mp', 'ha-bridge-frame', 'hoang-samsung', 'oh-readme-delay', 'oh-readme-orientation'],
    ['`evidence`: V2 = used by two or more Tizen-era projects, V1 = one project, list-only = only in the MIT key lists (mostly pre-Tizen names), never-send = service or factory code.',
      'Capability rule: show a control only for a V2 key, or after a device test confirms it.',
      'License: the names come from the MIT lists of samsung-tv-control ((c) 2020 Anton Palgunov) and samsungctl ((c) 2014 Lauri Niskanen). This file reproduces those lists, so THIRD_PARTY_NOTICES.md carries both MIT notices (and the in-app licenses screen once the app embeds the list).']),
  messageTemplate: { method: 'ms.remote.control', params: { Cmd: '{Click|Press|Release}', DataOfCmd: '{key}', Option: 'false', TypeOfRemote: 'SendRemoteKey' } },
  commands: [
    { cmd: 'Click', use: 'a single press' },
    { cmd: 'Press', use: 'start of a hold; follow with Release' },
    { cmd: 'Release', use: 'end of a hold' },
  ],
  canonical,
  keys: keyList,
});

// ---------------------------------------------------------------------------------------------
// discovery.json
{
  const uuid = PROFILES['2020'].uuid;
  const usn = `${uuid}::urn:samsung.com:device:RemoteControlReceiver:1`;
  const ssdp = (maxAge) => ['HTTP/1.1 200 OK', `CACHE-CONTROL: ${maxAge}`, 'DATE: Sun, 13 Dec 2026 09:00:00 GMT', 'EXT:', `LOCATION: http://${TV}:7676/smp_15_`,
    'SERVER: SHP, UPnP/1.0, Samsung UPnP SDK/1.0', 'ST: urn:samsung.com:device:RemoteControlReceiver:1', `USN: ${usn}`, 'Content-Length: 0', '', ''].join('\r\n');
  write('discovery', {
    ...head('discovery', 'discovery', 'Bonjour and SSDP records that point to a Samsung Tizen TV, and what to extract from them.', 'verified-multiple', 'discovery',
      ['kodi-tizen', 'iobroker-samsung', 'ha-manifest', 'ha-fx-ssdp', 'tox-autosearch', 'hb-ssdp'],
      ['Every candidate must be confirmed with GET /api/v2/ (rest-device-info-*).', 'Values are synthetic; record shapes follow the sources.']),
    bonjour: [
      { id: 'samsungmsf', status: 'verified-multiple', serviceType: '_samsungmsf._tcp', domain: 'local.', instanceName: uuid, txt: { se: `http://${TV}:8001/api/v2/` },
        expect: { samsungCandidate: true, infoUrl: `http://${TV}:8001/api/v2/`, deviceId: uuid },
        notes: ['Only the `se` TXT key is documented; other TXT keys must be ignored.', 'The SRV port was not captured: use the URL in `se`, else probe 8001.'] },
      { id: 'airplay', status: 'verified-single', serviceType: '_airplay._tcp', domain: 'local.', instanceName: '[TV] Samsung Q80 Series (55)', txt: { manufacturer: 'Samsung', model: 'QE55Q80TATXXU' },
        expect: { samsungCandidate: true, rule: 'TXT manufacturer starts with "samsung", case-insensitive' } },
      { id: 'airplay-other-vendor', status: 'modelled', serviceType: '_airplay._tcp', domain: 'local.', instanceName: 'Living Room', txt: { manufacturer: 'Example Corp', model: 'X1' },
        expect: { samsungCandidate: false } },
      { id: 'other-service-types', status: 'unverified', serviceTypes: ['_samsungmsf2._tcp', '_samsungtv._tcp', '_samsung._tcp'], notes: ['Probed by ioBroker; no capture. Browse them only if cheap.'] },
    ],
    ssdp: {
      searchTargets: [
        { st: 'urn:samsung.com:device:RemoteControlReceiver:1', status: 'verified-multiple' },
        { st: 'urn:samsung.com:service:MainTVAgent2:1', status: 'verified-single' },
        { st: 'urn:schemas-upnp-org:service:RenderingControl:1', status: 'verified-single', note: 'Only with manufacturer "Samsung Electronics" in the description.' },
      ],
      msearch: ['M-SEARCH * HTTP/1.1', 'HOST: 239.255.255.250:1900', 'MAN: "ssdp:discover"', 'MX: 2', 'ST: urn:samsung.com:device:RemoteControlReceiver:1', '', ''].join('\r\n'),
      msearchNotes: ['Send every M-SEARCH twice: TVs skip searches now and then ([hb-ssdp]).', 'Without the multicast entitlement, send the same request unicast to <ip>:1900.'],
      responses: [
        { id: 'colon-max-age', status: 'verified-single', raw: ssdp('max-age:1800'),
          expect: { samsungCandidate: true, maxAgeSeconds: 1800, host: TV, location: `http://${TV}:7676/smp_15_`, deviceId: uuid, st: 'urn:samsung.com:device:RemoteControlReceiver:1' },
          notes: ['Samsung writes "max-age:1800" (colon) where UPnP says "max-age=1800" ([ha-fx-ssdp]).', 'The LOCATION path is an example; only the host matters.'] },
        { id: 'equals-max-age', status: 'modelled', raw: ssdp('max-age=1800'),
          expect: { samsungCandidate: true, maxAgeSeconds: 1800, host: TV, location: `http://${TV}:7676/smp_15_`, deviceId: uuid, st: 'urn:samsung.com:device:RemoteControlReceiver:1' } },
      ],
      descriptionHints: { status: 'verified-single', service: 'urn:samsung.com:service:MultiScreenService:1', capability: { name: 'samsung:multiscreen:1', port: '8001' },
        notes: ['Seen in the RemoteControlReceiver description of a 2014 set with location "/ms/1.0/"; Tizen sets are expected to use "/api/v2/" [U].'] },
    },
  });
}

// ---------------------------------------------------------------------------------------------
// wol-magic-packet.json
{
  const ok = (id, mac, canonicalMac) => ({ id, mac, canonical: canonicalMac, packetHex: buildMagicPacket(mac).toString('hex') });
  const bad = (id, mac) => ({ id, mac, error: 'invalid-mac' });
  write('wol-magic-packet', {
    ...head('wol-magic-packet', 'wol', 'Wake-on-LAN magic packet for the MAC from device.wifiMac, how to send it, and MAC parsing cases.', 'verified-multiple', 'power',
      ['hb-wol', 'tox-samsung', 'oh-readme-wol', 'samsung-power-on'],
      ['Needs "Power On with Mobile" on the TV; may fail with a wired TV and an ARC/eARC soundbar; up to a minute after power-off the TV may ignore it ([oh-readme-wol]).',
        'iOS: broadcast needs the multicast entitlement; without it only the unicast send is possible.']),
    packet: { lengthBytes: 102, layout: '6 bytes 0xFF, then the 6-byte MAC 16 times' },
    send: { udpPort: 9, targets: ['the directed broadcast address of each IPv4 interface', 'unicast to the TV\'s last known IP'], repeat: 3, intervalMs: 100,
      evidence: 'V1', note: 'homebridge sends to broadcast and unicast, 3 times 100 ms apart ([hb-wol]); samsung-tv-control sends 30 packets.' },
    mock: { udpPort: 40009, note: 'The mock listens on UDP 40009 (port 9 needs privileges on some systems) and wakes when the packet matches --mac.' },
    cases: [
      ok('colon-lowercase', '02:00:00:12:34:56', '02:00:00:12:34:56'),
      ok('colon-uppercase', '02:00:00:AB:CD:EF', '02:00:00:ab:cd:ef'),
      ok('dash', '02-00-00-12-34-56', '02:00:00:12:34:56'),
      ok('bare', '020000123456', '02:00:00:12:34:56'),
      bad('too-short', '02:00:00:12:34'),
      bad('bad-hex', '02:00:00:12:34:zz'),
      bad('mixed-separators', '02:00-00:12-34:56'),
      bad('empty', ''),
      bad('all-zero', '00:00:00:00:00:00'),
      bad('broadcast', 'ff:ff:ff:ff:ff:ff'),
    ],
  });
}

// ---------------------------------------------------------------------------------------------
// fuzz-payloads.json (text-message payloads for the event decoder)
{
  const conn = (token, extraData = {}) => JSON.stringify({ data: { ...extraData, token }, event: 'ms.channel.connect' });
  const P = [];
  const add = (id, context, description, payload, expect, extra = {}) => P.push({ id, context, description, ...(typeof payload === 'string' ? { text: payload } : { generate: payload }), expect, ...extra });
  const ignore = { result: 'ignore' };
  const connected = (token) => ({ result: 'connected', token });
  // handshake context
  add('empty', 'handshake', 'Empty message', '', ignore);
  add('whitespace', 'handshake', 'Only whitespace', '   \n', ignore);
  add('json-null', 'handshake', 'JSON null', 'null', ignore);
  add('json-array', 'handshake', 'JSON array', '[]', ignore);
  add('json-string', 'handshake', 'A JSON string that looks like an event name', '"ms.channel.connect"', ignore);
  add('json-number', 'handshake', 'A JSON number', '42', ignore);
  add('empty-object', 'handshake', 'Object without event', '{}', ignore);
  add('event-number', 'handshake', 'event is a number', '{"event":42}', ignore);
  add('event-null', 'handshake', 'event is null', '{"event":null}', ignore);
  add('event-wrong-case', 'handshake', 'Event names are case-sensitive', '{"event":"MS.CHANNEL.CONNECT"}', ignore);
  add('connect-no-data', 'handshake', 'ms.channel.connect without data', '{"event":"ms.channel.connect"}', connected(null));
  add('connect-data-string', 'handshake', 'data is a string', '{"data":"oops","event":"ms.channel.connect"}', connected(null));
  add('connect-data-array', 'handshake', 'data is an array', '{"data":[],"event":"ms.channel.connect"}', connected(null));
  add('connect-token-null', 'handshake', 'token is null', conn(null), connected(null));
  add('connect-token-empty', 'handshake', 'token is an empty string', conn(''), connected(null));
  add('connect-token-string', 'handshake', 'Normal 8-digit token', conn('48213750'), connected('48213750'));
  add('connect-token-number', 'handshake', 'token is a JSON number', '{"data":{"token":48213750},"event":"ms.channel.connect"}', connected('48213750'));
  add('connect-token-fraction', 'handshake', 'token is a fractional number', '{"data":{"token":4821.5},"event":"ms.channel.connect"}', connected(null));
  add('connect-token-negative', 'handshake', 'token is negative', '{"data":{"token":-48213750},"event":"ms.channel.connect"}', connected(null));
  add('connect-token-huge-number', 'handshake', 'token number beyond 2^53', '{"data":{"token":1e30},"event":"ms.channel.connect"}', connected(null));
  add('connect-token-bool', 'handshake', 'token is a boolean', '{"data":{"token":true},"event":"ms.channel.connect"}', connected(null));
  add('connect-token-object', 'handshake', 'token is an object', '{"data":{"token":{"v":"1"}},"event":"ms.channel.connect"}', connected(null));
  add('connect-token-nul', 'handshake', 'token contains U+0000', '{"data":{"token":"4821\\u00003750"},"event":"ms.channel.connect"}', connected(null));
  add('connect-token-space', 'handshake', 'token contains a space', conn('4821 3750'), connected(null));
  add('connect-token-fullwidth', 'handshake', 'token uses full-width digits', conn('４８２１３７５０'), connected(null));
  add('connect-token-256', 'handshake', 'token of 256 printable ASCII characters (the accepted maximum)', conn('7'.repeat(256)), connected('7'.repeat(256)));
  add('connect-token-257', 'handshake', 'token of 257 characters (too long)', conn('7'.repeat(257)), connected(null));
  add('connect-attributes-token', 'handshake', 'No data.token, but our own client entry carries attributes.token', JSON.stringify({ data: { clients: [{ attributes: { name: NAME_B64, token: '48213750' }, connectTime: CLOCK, deviceName: NAME_B64, id: ID1, isHost: false }], id: ID1 }, event: 'ms.channel.connect' }), connected('48213750'), { evidence: 'V1' });
  add('connect-attributes-other-client', 'handshake', 'attributes.token only on another client\'s entry', JSON.stringify({ data: { clients: [{ attributes: { name: 'b3RoZXI=', token: '11112222' }, connectTime: CLOCK, deviceName: 'b3RoZXI=', id: 'other', isHost: false }], id: ID1 }, event: 'ms.channel.connect' }), connected(null));
  add('connect-clients-not-array', 'handshake', 'clients is a string', JSON.stringify({ data: { clients: 'x', id: ID1, token: '48213750' }, event: 'ms.channel.connect' }), connected('48213750'));
  add('connect-extra-fields', 'handshake', 'Unknown fields everywhere', JSON.stringify({ data: { futureField: { a: [1, 2] }, token: '48213750' }, event: 'ms.channel.connect', from: 'host', x: 1 }), connected('48213750'));
  add('connect-trailing-newline', 'handshake', 'Message ends with a newline (seen in a capture)', `${conn('48213750')}\n`, connected('48213750'), { evidence: 'V1' });
  add('unauthorized-with-data', 'handshake', 'unauthorized with an unexpected data object', '{"data":{"reason":"x"},"event":"ms.channel.unauthorized"}', { result: 'denied' });
  add('unauthorized-from-host', 'handshake', 'unauthorized with from: host', '{"event":"ms.channel.unauthorized","from":"host"}', { result: 'denied' });
  add('timeout', 'handshake', 'Prompt timeout', '{"event":"ms.channel.timeOut"}', { result: 'prompt-timeout' });
  add('timeout-wrong-case', 'handshake', 'Lower-case timeout is not the documented event', '{"event":"ms.channel.timeout"}', ignore);
  add('pre-event-touch', 'handshake', 'Non-terminal event before connect', '{"event":"ms.remote.touchEnable"}', ignore);
  add('error-before-connect', 'handshake', 'ms.error during the handshake', '{"data":{"message":"x"},"event":"ms.error"}', ignore);
  add('bom-prefix', 'handshake', 'Leading U+FEFF', '﻿{"event":"ms.channel.timeOut"}', { result: 'any' }, { note: 'Parsers differ on a leading BOM; never crash.' });
  add('truncated', 'handshake', 'Truncated JSON', '{"data":{"token":"482', ignore);
  add('trailing-garbage', 'handshake', 'Valid JSON followed by garbage', '{"event":"ms.channel.timeOut"}xyz', ignore);
  add('duplicate-keys', 'handshake', 'Duplicate "event" keys', '{"event":"ms.channel.timeOut","event":"ms.channel.unauthorized"}', { result: 'any' }, { note: 'The winning key depends on the parser; never crash.' });
  add('nul-in-event', 'handshake', 'U+0000 inside the event name', '{"event":"ms.channel.time\\u0000Out"}', ignore);
  add('lone-surrogate', 'handshake', 'Unpaired UTF-16 surrogate escape', '{"event":"\\ud800"}', ignore);
  add('deep-nesting', 'handshake', '100000 nested arrays in data', { parts: [{ text: '{"event":"x","data":' }, { text: '[', times: 100000 }, { text: ']', times: 100000 }, { text: '}' }] }, ignore, { note: 'Must not overflow the stack: a parser error is fine.' });
  add('long-event-name', 'handshake', 'Event name of 100000 characters', { parts: [{ text: '{"event":"' }, { text: 'x', times: 100000 }, { text: '"}' }] }, ignore);
  // session context
  const apps = (list) => JSON.stringify({ data: { data: list }, event: 'ed.installedApp.get', from: 'host' });
  add('app-list-valid', 'session', 'Two valid entries', apps([{ appId: '111299001912', app_type: 2, icon: '/i.png', is_lock: 0, name: 'YouTube' }, { appId: 'org.tizen.browser', app_type: 4, icon: '/b.png', is_lock: 0, name: 'Internet' }]),
    { result: 'app-list', apps: [{ appId: '111299001912', name: 'YouTube', launchType: 'DEEP_LINK' }, { appId: 'org.tizen.browser', name: 'Internet', launchType: 'NATIVE_LAUNCH' }] });
  add('app-list-empty', 'session', 'Empty list', apps([]), { result: 'app-list', apps: [] });
  add('app-list-not-array', 'session', 'data.data is a string', '{"data":{"data":"x"},"event":"ed.installedApp.get"}', { result: 'app-list-invalid' });
  add('app-list-no-data', 'session', 'No data at all', '{"event":"ed.installedApp.get"}', { result: 'app-list-invalid' });
  add('app-list-bad-entries', 'session', 'Invalid entries are skipped, valid ones kept', apps([{ appId: 123, name: 'A' }, { appId: '1', name: null }, null, 'x', { appId: '', name: 'B' }, { appId: '3201907018807', name: 'Netflix', app_type: '2' }, { appId: 'org.tizen.browser', name: 'Internet', app_type: '4' }, { appId: '3201512006785', name: 'Prime Video', app_type: 99 }]),
    { result: 'app-list', apps: [{ appId: '3201907018807', name: 'Netflix', launchType: 'DEEP_LINK' }, { appId: 'org.tizen.browser', name: 'Internet', launchType: 'NATIVE_LAUNCH' }, { appId: '3201512006785', name: 'Prime Video', launchType: 'DEEP_LINK' }] },
    { note: 'app_type may arrive as a numeric string; unknown types launch with DEEP_LINK [M].' });
  add('app-list-long-values', 'session', 'appId over 128 or name over 256 characters: entry skipped', apps([{ appId: '9'.repeat(129), name: 'Long id', app_type: 2 }, { appId: '111299001912', name: 'N'.repeat(257), app_type: 2 }, { appId: '111299001912', name: 'YouTube', app_type: 2 }]),
    { result: 'app-list', apps: [{ appId: '111299001912', name: 'YouTube', launchType: 'DEEP_LINK' }] });
  // JSON escapes keep the bidi controls out of the fixture file itself.
  add('app-list-names-cleaned', 'session', 'Names are cleaned like the TV name: control characters become spaces, bidi controls are dropped, the ends are trimmed; an entry whose name is left empty is skipped',
    '{"data":{"data":[{"appId":"111299001912","app_type":2,"name":" \\u202eYou\\u0007Tube\\n "},{"appId":"3201907018807","app_type":2,"name":"\\u200f \\t"}]},"event":"ed.installedApp.get","from":"host"}',
    { result: 'app-list', apps: [{ appId: '111299001912', name: 'You Tube', launchType: 'DEEP_LINK' }] });
  add('launch-ok-number', 'session', 'Launch acknowledged with 200', '{"data":200,"event":"ed.apps.launch","from":"host"}', { result: 'launch-ack', ok: true });
  add('launch-ok-string', 'session', 'Launch acknowledged with "200"', '{"data":"200","event":"ed.apps.launch","from":"host"}', { result: 'launch-ack', ok: true }, { note: 'openHAB compares the data as a string.' });
  add('launch-404', 'session', 'Launch answered with 404', '{"data":404,"event":"ed.apps.launch","from":"host"}', { result: 'launch-ack', ok: false });
  add('launch-no-data', 'session', 'Launch reply without data', '{"event":"ed.apps.launch"}', { result: 'launch-ack', ok: false });
  add('launch-number-overflow', 'session', 'data is 1e400', '{"data":1e400,"event":"ed.apps.launch"}', { result: 'any' }, { note: 'Some parsers reject the number, others read infinity; either way it is not a success.' });
  add('error-message', 'session', 'ms.error with a message', '{"data":{"message":"unrecognized method value : x"},"event":"ms.error"}', { result: 'error', message: 'unrecognized method value : x' });
  add('error-message-number', 'session', 'ms.error message is a number', '{"data":{"message":42},"event":"ms.error"}', { result: 'error', message: null });
  add('error-no-data', 'session', 'ms.error without data', '{"event":"ms.error"}', { result: 'error', message: null });
  add('ime-update', 'session', 'Current field text', `{"data":"${b64('Hello')}","event":"ms.remote.imeUpdate"}`, { result: 'ime-update', text: 'Hello' });
  add('ime-update-unicode', 'session', 'Turkish text', `{"data":"${b64('İstanbul’da kahve')}","event":"ms.remote.imeUpdate"}`, { result: 'ime-update', text: 'İstanbul’da kahve' });
  add('ime-update-empty', 'session', 'Empty field', '{"data":"","event":"ms.remote.imeUpdate"}', { result: 'ime-update', text: '' });
  add('ime-update-not-base64', 'session', 'Not base64', '{"data":"%%%","event":"ms.remote.imeUpdate"}', ignore);
  add('ime-update-invalid-utf8', 'session', 'Base64 of the bytes FF FE FD (not UTF-8)', '{"data":"//79","event":"ms.remote.imeUpdate"}', ignore);
  add('ime-update-number', 'session', 'data is a number', '{"data":12,"event":"ms.remote.imeUpdate"}', ignore);
  add('ime-update-no-padding', 'session', 'Base64 without padding', '{"data":"SGVsbG8","event":"ms.remote.imeUpdate"}', { result: 'any' }, { note: 'Some decoders accept missing padding (java.util.Base64), others do not.' });
  add('ime-update-noncanonical', 'session', 'Base64 whose unused bits are set (QR== instead of QQ==)', '{"data":"QR==","event":"ms.remote.imeUpdate"}', ignore,
    { note: 'Lenient decoders read both as "A"; only canonical base64 is taken, so every platform agrees.' });
  add('connect-in-session', 'session', 'A second ms.channel.connect after the handshake', conn('99990000'), ignore, { note: 'Never replace the stored token outside the handshake [M].' });
  add('unauthorized-in-session', 'session', 'unauthorized after the handshake', '{"event":"ms.channel.unauthorized"}', ignore, { note: 'If the TV revokes access it also drops the socket; the next handshake reports it [M].' });
  add('unknown-event', 'session', 'Unknown event', '{"data":{"a":1},"event":"ms.future.event"}', ignore);
  add('no-event', 'session', 'Message without event', '{"data":200}', ignore);
  add('max-size', 'session', 'Exactly 1 MiB (1048576 bytes): accepted', { totalBytes: 1048576, parts: [{ text: '{"data":{"pad":"' }, { text: 'a', fill: true }, { text: '"},"event":"ms.channel.ready"}' }] }, ignore, { expectedBytes: 1048576 });
  add('oversized', 'session', '1 MiB + 1 byte: rejected', { totalBytes: 1048577, parts: [{ text: '{"data":{"pad":"' }, { text: 'a', fill: true }, { text: '"},"event":"ms.channel.ready"}' }] }, { result: 'reject-oversized' }, { expectedBytes: 1048577 });
  add('oversized-multibyte', 'session', 'Over 1 MiB in UTF-8 bytes although under 1 Mi characters', { totalBytes: 1048579, parts: [{ text: '{"data":{"pad":"' }, { text: 'é', fill: true }, { text: '"},"event":"ms.channel.ready"}' }] }, { result: 'reject-oversized' }, { expectedBytes: 1048578 });
  write('fuzz-payloads', {
    ...head('fuzz-payloads', 'fuzz-payloads', 'Text-message payloads for the event decoder: malformed, truncated, wrongly typed and oversized messages, with the expected decoder result.', 'modelled', 'errors',
      ['stws-events', 'oh-wsremote', 'ape-114', 'tox-samsung', 'stws-fx-connect'],
      ['The decoding rules behind `expect` are Telemote\'s (README "Decoder rules"); TV messages are the source only where a case says so.',
        '`context` "handshake" = before a terminal event, "session" = after ms.channel.connect.',
        'Generated cases: rebuild the text from `generate` (README "Generated cases"); `expectedBytes` is the UTF-8 size of the result.']),
    maxMessageBytes: 1048576,
    cases: P,
  });
}

// ---------------------------------------------------------------------------------------------
// fuzz-frames.json (raw TV -> app WebSocket frames for the transport)
{
  const F = [];
  const add = (id, description, bytes, expect, extra = {}) => F.push({ id, description, ...(typeof bytes === 'string' ? { hex: bytes } : { generate: bytes }), expect, ...extra });
  add('text', 'Unmasked text frame "Hello"', '810548656c6c6f', { result: 'deliver-text', text: 'Hello' });
  add('text-fragmented', 'Text in two fragments', '010348656c80026c6f', { result: 'deliver-text', text: 'Hello' });
  add('ping', 'Ping with a 4-byte payload', '890401020304', { result: 'pong', payloadHex: '01020304' });
  add('ping-between-fragments', 'Ping between two text fragments', '010348656c890080026c6f', { result: 'deliver-text', text: 'Hello', alsoPong: true });
  add('close-1000', 'Close 1000', '880203e8', { result: 'close', code: 1000 });
  add('close-empty', 'Close without a status code', '8800', { result: 'close', code: 1005 });
  add('close-4000-reason', 'Close 4000 with reason "Bye"', '88050fa0427965', { result: 'close', code: 4000, reason: 'Bye' });
  add('pong-unsolicited', 'Unsolicited pong', '8a00', { result: 'ignore' });
  add('binary', 'Binary frame (Samsung sends text only)', '8203010203', { result: 'deliver-binary', adapter: 'ignore' });
  add('text-empty', 'Empty text frame', '8100', { result: 'deliver-text', text: '' });
  add('masked-server-frame', 'Masked frame from the server (RFC 6455 §5.1 example bytes)', '818537fa213d7f9f4d5158', { result: 'fail', code: 1002 });
  add('rsv1', 'RSV1 set without an extension', 'c10548656c6c6f', { result: 'fail', code: 1002 });
  add('rsv2', 'RSV2 set', 'a10548656c6c6f', { result: 'fail', code: 1002 });
  add('rsv3', 'RSV3 set', '910548656c6c6f', { result: 'fail', code: 1002 });
  add('opcode-3', 'Reserved data opcode 0x3', '8300', { result: 'fail', code: 1002 });
  add('opcode-b', 'Reserved control opcode 0xB', '8b00', { result: 'fail', code: 1002 });
  add('control-too-long', 'Ping with a 126-byte payload', { parts: [{ hex: '897e007e' }, { hex: '00', times: 126 }] }, { result: 'fail', code: 1002 });
  add('control-fragmented', 'Ping with FIN = 0', '0900', { result: 'fail', code: 1002 });
  add('continuation-without-start', 'Continuation frame first', '8003616263', { result: 'fail', code: 1002 });
  add('text-inside-fragmented', 'New text frame while a fragmented message is open', '010161010162', { result: 'fail', code: 1002 });
  add('invalid-utf8', 'Text with C3 28', '8102c328', { result: 'fail', code: 1007 });
  add('overlong-utf8', 'Overlong encoding C0 AF', '8102c0af', { result: 'fail', code: 1007 });
  add('surrogate-utf8', 'UTF-8 encoded surrogate ED A0 80', '8103eda080', { result: 'fail', code: 1007 });
  add('truncated-utf8', 'Text ending inside a multibyte sequence (E2 82)', '8102e282', { result: 'fail', code: 1007 });
  add('invalid-utf8-across-fragments', 'C3 28 split across two fragments', '0101c3800128', { result: 'fail', code: 1007 });
  add('truncated-payload', 'Header announces 5 bytes, 3 arrive', '810548656c', { result: 'incomplete' }, { note: 'Nothing is delivered; when the TCP connection then ends, the close is abnormal (1006).' });
  add('truncated-length', 'Extended 16-bit length cut short', '817e00', { result: 'incomplete' });
  add('non-minimal-length', '16-bit length used for 5 bytes', '817e000548656c6c6f', { result: 'implementation-defined', mockClient: 'deliver-text' }, { note: 'RFC 6455 §5.2 requires minimal lengths from senders; receivers differ.' });
  add('length-msb-set', '64-bit length with the most significant bit set', '817f8000000000000000', { result: 'fail', code: 1002 });
  add('length-huge', '64-bit length of 2^40 bytes, no payload', '817f0000010000000000', { result: 'fail', code: 1009 }, { note: 'Reject from the header alone; never allocate the announced size.' });
  add('oversized-text', 'Text of 1 MiB + 1 byte', { parts: [{ hex: '817f0000000000100001' }, { hex: '61', times: 1048577 }] }, { result: 'fail', code: 1009 });
  add('oversized-fragmented', 'Two fragments totalling 1 MiB + 1 byte', { parts: [{ hex: '017f0000000000080000' }, { hex: '61', times: 524288 }, { hex: '807f0000000000080001' }, { hex: '61', times: 524289 }] }, { result: 'fail', code: 1009 });
  add('max-size-text', 'Text of exactly 1 MiB', { parts: [{ hex: '817f0000000000100000' }, { hex: '61', times: 1048576 }] }, { result: 'deliver-text', textBytes: 1048576 });
  add('close-1-byte', 'Close with a 1-byte payload', '880103', { result: 'fail', code: 1002 });
  add('close-code-999', 'Close code 999', '880203e7', { result: 'fail', code: 1002 });
  add('close-code-1005', 'Close code 1005 (must not be sent)', '880203ed', { result: 'fail', code: 1002 });
  add('close-code-1006', 'Close code 1006 (must not be sent)', '880203ee', { result: 'fail', code: 1002 });
  add('close-code-1015', 'Close code 1015 (must not be sent)', '880203f7', { result: 'fail', code: 1002 });
  add('close-code-5000', 'Close code 5000 (undefined range)', '88021388', { result: 'fail', code: 1002 });
  add('close-invalid-utf8-reason', 'Close reason with C3 28', '880403e8c328', { result: 'fail', code: 1007 });
  write('fuzz-frames', {
    ...head('fuzz-frames', 'fuzz-frames', 'Raw TV -> app WebSocket frames (malformed, truncated, oversized) and how an RFC 6455 client must react.', 'modelled', 'errors',
      ['stws-events'],
      ['These test the transport, not Samsung behaviour: expectations follow RFC 6455 §5 and §7 with a 1 MiB message limit.',
        'Adapter-level rule for every "fail": the session ends with a transport error, the adapter reports the disconnect and reconnects with backoff; it never crashes.',
        'Clients built on a platform WebSocket (NWProtocolWebSocket, OkHttp) may surface "fail" as a generic error instead of sending the exact close code.',
        'Generated cases: concatenate `parts` (`hex` repeated `times`).']),
    maxMessageBytes: 1048576,
    cases: F,
  });
}

// ---------------------------------------------------------------------------------------------
let differing = 0;
for (const [name, content] of outputs) {
  const file = path.join(OUT, `${name}.json`);
  const current = fs.existsSync(file) ? fs.readFileSync(file, 'utf8') : null;
  if (current === content) continue;
  differing += 1;
  if (CHECK) console.error(`differs: shared/protocol-fixtures/samsung/${name}.json`);
  else fs.writeFileSync(file, content);
}
const stray = fs.readdirSync(OUT).filter((f) => f.endsWith('.json') && !outputs.has(f.slice(0, -5)));
for (const f of stray) console.error(`not produced by the generator: shared/protocol-fixtures/samsung/${f}`);
if (CHECK) {
  const ok = differing === 0 && stray.length === 0;
  console.log(ok ? `${outputs.size} fixtures up to date` : 'fixtures out of date: run node tools/mock-tvs/samsung/gen-fixtures.mjs');
  process.exitCode = ok ? 0 : 1;
} else {
  console.log(`${outputs.size} fixtures, ${differing} written`);
}
