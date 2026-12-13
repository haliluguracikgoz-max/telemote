#!/usr/bin/env node
// Command-line runner for the mock Samsung Tizen TV. TEST ONLY: see README.md.
//
//   node tools/mock-tvs/samsung/server.mjs --profile 2020 --prompt accept

import { parseArgs } from 'node:util';

import { DEFAULT_OPTIONS, POWER_STATES, PROMPT_MODES, createMockSamsungTV } from './lib/mock-tv.mjs';
import { PROFILES, PROFILE_NAMES } from './lib/profiles.mjs';

const HELP = `Mock Samsung Tizen TV (Multiscreen API) for tests. Node >= 22, no dependencies.

Usage: node tools/mock-tvs/samsung/server.mjs [options]

Network
  --host <addr>             bind address (default 127.0.0.1)
  --http-port <n>           info, REST and ws:// remote channel (default 8001; 0 = any)
  --https-port <n>          same over TLS, wss:// (default 8002; 0 = any)
  --wol-port <n>            UDP port for Wake-on-LAN packets (default 40009; 0 = any)
  --no-wol                  no Wake-on-LAN listener
  --advertise-host <addr>   address shown in the info body (default: the bind address)

Device
  --profile <name>          ${PROFILE_NAMES.join(' | ')} (default 2020)
  --tv-name <text>          device.name shown in the info body
  --mac <mac>               MAC for device.wifiMac and Wake-on-LAN (default ${DEFAULT_OPTIONS.mac})
  --power <state>           ${POWER_STATES.join(' | ')} at start (default on)
  --standby-window <ms>     network standby after power-off before going dark (default 20000)
  --boot-delay <ms>         Wake-on-LAN to "on" (default 3000)
  --frame-hold <ms>         The Frame: KEY_POWER hold that switches off (default 3000)
  --app-list <on|off>       answer ed.installedApp.get (default: profile)
  --launch-ack <on|off>     acknowledge ed.apps.launch (default: profile)
  --pre-events <list>       comma-separated events sent before the pairing result, or "none"

Pairing
  --prompt <mode>           ${PROMPT_MODES.join(' | ')} (default accept)
  --prompt-delay <ms>       time until accept/deny (default 1500)
  --prompt-timeout <ms>     time until ms.channel.timeOut (default 30000; 0 = instant)
  --connect-delay <ms>      time until a client the TV already allowed is connected (default 0)
  --pair <name:token>       a client the TV already allowed (repeatable)
  --deny <name>             a client the TV already denied (repeatable)
  --rotate-token            a connect with a valid token gets a new token
  --token-type <type>       string | number (default string)
  --max-token-issues <n>    stop sending tokens to a name after n issues
  --deterministic           fixed connectTime, client ids and tokens (as in the fixtures)

Channel
  --ping-interval <ms>      TV-initiated WebSocket pings (default 5000; 0 = off)
  --answer-client-pings     answer client pings (real TVs do not)
  --require-pong            drop clients that miss two pings
  --max-message <bytes>     largest accepted message (default 1048576)

Other
  --quiet                   no log lines
  -h, --help                this text

Control API (JSON) on the HTTP port: GET /__mock/state, POST /__mock/reset | config | prompt |
ime | touch | inject | power | disconnect. Details in README.md.`;

let values;
try {
  ({ values } = parseArgs({
    options: {
      host: { type: 'string', default: '127.0.0.1' },
      'http-port': { type: 'string', default: '8001' },
      'https-port': { type: 'string', default: '8002' },
      'wol-port': { type: 'string', default: '40009' },
      'no-wol': { type: 'boolean', default: false },
      'advertise-host': { type: 'string' },
      profile: { type: 'string', default: '2020' },
      'tv-name': { type: 'string' },
      mac: { type: 'string', default: DEFAULT_OPTIONS.mac },
      power: { type: 'string', default: 'on' },
      'standby-window': { type: 'string', default: '20000' },
      'boot-delay': { type: 'string', default: '3000' },
      'frame-hold': { type: 'string', default: '3000' },
      'app-list': { type: 'string' },
      'launch-ack': { type: 'string' },
      'pre-events': { type: 'string' },
      prompt: { type: 'string', default: 'accept' },
      'prompt-delay': { type: 'string', default: '1500' },
      'prompt-timeout': { type: 'string', default: '30000' },
      'connect-delay': { type: 'string', default: '0' },
      pair: { type: 'string', multiple: true, default: [] },
      deny: { type: 'string', multiple: true, default: [] },
      'rotate-token': { type: 'boolean', default: false },
      'token-type': { type: 'string', default: 'string' },
      'max-token-issues': { type: 'string' },
      deterministic: { type: 'boolean', default: false },
      'ping-interval': { type: 'string', default: '5000' },
      'answer-client-pings': { type: 'boolean', default: false },
      'require-pong': { type: 'boolean', default: false },
      'max-message': { type: 'string', default: '1048576' },
      quiet: { type: 'boolean', default: false },
      help: { type: 'boolean', short: 'h', default: false },
    },
  }));
} catch (err) {
  console.error(`${err.message}\n\nRun with --help for the options.`);
  process.exit(2);
}

if (values.help) {
  console.log(HELP);
  process.exit(0);
}

function int(name, min = 0) {
  const raw = values[name];
  if (!/^\d+$/.test(raw ?? '') || Number(raw) < min) {
    console.error(`--${name} needs a whole number >= ${min} (got "${raw}")`);
    process.exit(2);
  }
  return Number(raw);
}

function onOff(name) {
  const raw = values[name];
  if (raw === undefined) return null;
  if (raw !== 'on' && raw !== 'off') {
    console.error(`--${name} must be "on" or "off"`);
    process.exit(2);
  }
  return raw === 'on';
}

const paired = values.pair.map((entry) => {
  const i = entry.lastIndexOf(':');
  if (i <= 0 || i === entry.length - 1) {
    console.error(`--pair needs name:token (got "${entry}")`);
    process.exit(2);
  }
  return { name: entry.slice(0, i), token: entry.slice(i + 1) };
});

const options = {
  host: values.host,
  httpPort: int('http-port'),
  httpsPort: int('https-port'),
  wolPort: values['no-wol'] ? null : int('wol-port'),
  advertise: values['advertise-host'] ? { host: values['advertise-host'] } : null,
  profile: values.profile,
  tvName: values['tv-name'] ?? null,
  mac: values.mac,
  power: values.power,
  standbyWindowMs: int('standby-window'),
  bootDelayMs: int('boot-delay'),
  frameHoldMs: int('frame-hold'),
  appList: onOff('app-list'),
  launchAck: onOff('launch-ack'),
  preEvents: values['pre-events'] === undefined ? null : values['pre-events'] === 'none' ? [] : values['pre-events'].split(',').map((s) => s.trim()).filter(Boolean),
  prompt: values.prompt,
  promptDelayMs: int('prompt-delay'),
  promptTimeoutMs: int('prompt-timeout'),
  connectDelayMs: int('connect-delay'),
  paired,
  denied: values.deny,
  rotateToken: values['rotate-token'],
  tokenType: values['token-type'],
  maxTokenIssues: values['max-token-issues'] === undefined ? Infinity : int('max-token-issues', 1),
  pingIntervalMs: int('ping-interval'),
  answerClientPings: values['answer-client-pings'],
  requirePong: values['require-pong'],
  maxMessageBytes: int('max-message', 126),
  log: values.quiet ? null : (line) => console.log(`${new Date().toISOString()} ${line}`),
};

if (values.deterministic) {
  Object.assign(options, {
    clockMs: 1797152400000, // 2026-12-13T09:00:00Z, the value used in the fixtures
    clientIds: ['5dab82a8-7742-46e0-9cca-421c81d8e8a', 'dc002052-e92c-4c5d-91c1-075a8b7b2ee', '2ee9ac59-ed8b-48f4-9e87-f6e47b52623'],
    tokens: ['48213750', '73920516', '11223344'],
  });
}

const LOOPBACK = new Set(['127.0.0.1', '::1', 'localhost']);
if (!LOOPBACK.has(options.host)) {
  console.warn('WARNING: the mock listens beyond loopback. Its TLS key is a public test file; use it only on a trusted test network.');
}

let tv;
try {
  tv = await createMockSamsungTV(options);
} catch (err) {
  console.error(`could not start the mock: ${err.message}`);
  process.exit(1);
}

console.log(`Mock Samsung TV "${PROFILES[options.profile].summary}"`);
console.log(`  info + REST + ws://  http://${options.host}:${tv.ports.http}/api/v2/`);
console.log(`  TLS (wss://)         https://${options.host}:${tv.ports.https}/api/v2/  (self-signed TEST certificate)`);
if (tv.ports.wol) console.log(`  Wake-on-LAN          udp://${options.host}:${tv.ports.wol}  (MAC ${options.mac})`);
console.log(`  control API          http://${options.host}:${tv.ports.http}/__mock/state`);
console.log('Press Ctrl+C to stop.');

let stopping = false;
async function shutdown() {
  if (stopping) return;
  stopping = true;
  await tv.stop();
  process.exit(0);
}
process.on('SIGINT', shutdown);
process.on('SIGTERM', shutdown);
