#!/usr/bin/env node
// Telemote LG webOS mock TV (TEST ONLY). Usage: node tools/mock-tvs/lg/server.mjs --help
// Zero dependencies, Node >= 22. See README.md in this folder.

import { createInterface } from 'node:readline';

import { MockLgTv, PROFILES } from './lib/mock-tv.mjs';

const USAGE = `Telemote LG webOS mock TV (TEST ONLY: not an LG product; never expose it to untrusted networks)

Usage: node tools/mock-tvs/lg/server.mjs [options]

  --profile <name>            webos26 (default) | webos6 | legacy
  --host <addr>               listen address (default 127.0.0.1; 0.0.0.0 to reach it from a phone)
  --advertised-host <addr>    address put into socketPath / icon URLs (default: the address the client used)
  --ws-port <n>               plain WebSocket port (default 3000)
  --wss-port <n>              TLS WebSocket port (default 3001)
  --wol-port <n|off>          UDP port for Wake-on-LAN magic packets (default 9; off disables)
  --cert <file> --key <file>  TLS certificate and key (default: certs/mock-tv-*.pem, TEST ONLY)
  --prompt <mode>             accept (default) | deny | timeout | manual (answer with a / d on stdin)
  --prompt-delay-ms <n>       delay before an automatic accept / deny (default 300)
  --prompt-timeout-ms <n>     the prompt disappears with 403 cancelled after n ms (default 120000)
  --pin <digits>              PIN shown for PIN pairing (default: random 6 digits)
  --client-key <key>          a client key the TV already knows (repeatable; test values only)
  --state-file <file>         persist issued client keys in a JSON file (test data only)
  --registered-without-key    answer a key reuse with "registered" without client-key
  --booting <n>               answer the next n registrations with 400 prevent registering...
  --no-channels               no tuned channels (getChannelList closes the socket)
  --foreground-app <appId>    initial foreground app (default com.webos.app.livetv)
  --power <state>             initial power state: Active | "Screen Off" | "Active Standby" | off
  --quick-start               turnOff goes to Active Standby and stays reachable
  --off-delay-ms <n>          turnOff: delay before the TV drops its connections (default 500)
  --wake-delay-ms <n>         WOL: delay before the TV is reachable again (default 1500)
  --fragment-size <n>         send every message in WebSocket fragments of n bytes
  --no-pong                   do not answer WebSocket pings
  --allow-duplicate-ids       answer requests that reuse an id (a real TV ignores them)
  --no-control-uris           disable the ssap://mock/* test control URIs
  --verbose                   log every frame (client keys redacted)
  --help                      this text

Interactive commands (stdin): a / d accept or decline the pairing prompt, p show the PIN,
v+ v- m volume up / down / mute (TV remote), c+ c- channel up / down, f / b focus or blur a text
field, u <appId> uninstall an app, off power off, on wake, s state, e recent events, q quit.`;

const int = (v) => {
  if (!/^\d+$/.test(v ?? '')) throw new Error(`expected a non-negative integer, got ${v}`);
  return Number(v);
};
const port = (v) => {
  const n = int(v);
  if (n > 65535) throw new Error(`invalid port ${v}`);
  return n;
};

const FLAGS = {
  '--registered-without-key': ['registeredWithoutKey', true],
  '--no-channels': ['noChannels', true],
  '--quick-start': ['quickStart', true],
  '--no-pong': ['noPong', true],
  '--allow-duplicate-ids': ['ignoreDuplicateIds', false],
  '--no-control-uris': ['controlUris', false],
};
const VALUES = {
  '--profile': ['profile', String],
  '--host': ['host', String],
  '--advertised-host': ['advertisedHost', String],
  '--ws-port': ['wsPort', port],
  '--wss-port': ['wssPort', port],
  '--cert': ['cert', String],
  '--key': ['key', String],
  '--prompt': ['prompt', String],
  '--prompt-delay-ms': ['promptDelayMs', int],
  '--prompt-timeout-ms': ['promptTimeoutMs', int],
  '--pin': ['pin', String],
  '--state-file': ['stateFile', String],
  '--booting': ['booting', int],
  '--foreground-app': ['foregroundAppId', String],
  '--power': ['power', String],
  '--off-delay-ms': ['offDelayMs', int],
  '--wake-delay-ms': ['wakeDelayMs', int],
  '--fragment-size': ['fragmentSize', int],
};

function parseArgs(argv) {
  const options = { wolPort: 9, wolOptional: true, clientKeys: [] };
  let verbose = false;
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    if (arg === '--help' || arg === '-h') return { help: true };
    if (arg === '--verbose') {
      verbose = true;
    } else if (Object.hasOwn(FLAGS, arg)) {
      const [key, value] = FLAGS[arg];
      options[key] = value;
    } else if (arg === '--wol-port') {
      const value = argv[++i];
      options.wolPort = value === 'off' ? null : port(value);
    } else if (arg === '--client-key') {
      const value = argv[++i];
      if (!value) throw new Error('--client-key needs a value');
      options.clientKeys.push(value);
    } else if (Object.hasOwn(VALUES, arg)) {
      const [key, convert] = VALUES[arg];
      const value = argv[++i];
      if (value === undefined) throw new Error(`${arg} needs a value`);
      options[key] = convert(value);
    } else {
      throw new Error(`unknown option ${arg} (see --help)`);
    }
  }
  if (options.pin !== undefined && !/^\d{4,8}$/.test(options.pin)) throw new Error('--pin must be 4 to 8 digits');
  return { options, verbose };
}

const IMPORTANT = new Set([
  'connected', 'disconnected', 'hello-ignored', 'register', 'prompt-shown', 'pin-shown', 'prompt-accepted', 'prompt-declined',
  'prompt-timeout', 'pin-accepted', 'pin-rejected', 'registered', 'signed-manifest-rejected', 'origin-rejected', 'ws-port-closed',
  'duplicate-id-ignored', 'malformed-message', 'protocol-error', 'pointer-connected', 'pointer-disconnected', 'pointer',
  'pointer-malformed', 'ime', 'ime-focus', 'toast', 'launch', 'open', 'close-app', 'foreground', 'channel', 'volume', 'media',
  'power', 'wol', 'wol-ignored', 'wol-invalid', 'wol-unavailable', 'inject', 'upgrade-rejected', 'channel-list-closed-socket',
  'app-uninstalled', 'state-file-error', 'state-file-unreadable', 'configured', 'reset', 'tls-error',
]);

function formatEvent(event) {
  const { seq, t, type, ...rest } = event;
  const time = new Date(t).toISOString().slice(11, 23);
  const details = Object.entries(rest).map(([k, v]) => `${k}=${typeof v === 'string' ? v : JSON.stringify(v)}`).join(' ');
  return `${time} ${type}${details ? ` ${details}` : ''}`;
}

async function main() {
  let parsed;
  try {
    parsed = parseArgs(process.argv.slice(2));
  } catch (error) {
    console.error(error.message);
    process.exit(2);
  }
  if (parsed.help) {
    console.log(USAGE);
    return;
  }
  const { options, verbose } = parsed;
  const log = (line) => console.log(`${new Date().toISOString().slice(11, 23)} ${line}`);
  const mock = new MockLgTv({ ...options, log: verbose ? log : null });
  mock.on('event', (event) => {
    if (event.type === 'request' || (!verbose && !IMPORTANT.has(event.type))) return;
    console.log(formatEvent(event));
    if (event.type === 'prompt-shown' && mock.options.prompt === 'manual') console.log('  -> pairing prompt on the TV: type a (accept) or d (decline)');
  });
  await mock.start();

  const o = mock.options;
  const info = mock.data.networkInfo;
  const shownHost = o.host === '0.0.0.0' ? '<this machine>' : o.host;
  console.log(`Telemote LG mock TV (TEST ONLY), profile ${mock.profileName}`);
  console.log(`  wss://${shownHost}:${mock.wssPort}/`);
  console.log(`  ws://${shownHost}:${mock.wsPort}/${PROFILES[mock.profileName].wsMode === 'close-after-accept' ? '  (accepts TCP then closes, like webOS 26)' : ''}`);
  console.log(`  TLS certificate SHA-256 (TEST ONLY): ${mock.certFingerprint256}`);
  const wolProblem = mock.events.find((e) => e.type === 'wol-unavailable');
  console.log(mock.wolPort !== null
    ? `  Wake-on-LAN: UDP port ${mock.wolPort}, MACs ${info.wiredInfo.macAddress} (wired), ${info.wifiInfo.macAddress} (Wi-Fi)`
    : wolProblem
      ? `  Wake-on-LAN: unavailable (${wolProblem.message}); try --wol-port 9009`
      : '  Wake-on-LAN: off');
  console.log(`  Pairing prompt: ${o.prompt}${o.prompt === 'accept' || o.prompt === 'deny' ? ` after ${o.promptDelayMs} ms` : ''}; known client keys: ${mock.state.clientKeys.size}`);
  console.log('  Type a command (a, d, p, v+, v-, m, c+, c-, f, b, u <appId>, off, on, s, e, q) or Ctrl+C to quit.');

  let stopping = false;
  const stop = async () => {
    if (stopping) return;
    stopping = true;
    // A connection that never closes must not keep the mock alive after a stop request.
    setTimeout(() => process.exit(0), 1000);
    await mock.stop();
    process.exit(0);
  };
  process.on('SIGINT', stop);
  process.on('SIGTERM', stop);

  const rl = createInterface({ input: process.stdin });
  rl.on('line', (line) => {
    const [command, argument] = line.trim().split(/\s+/, 2);
    const say = (text) => console.log(`  ${text}`);
    switch (command) {
      case '':
        return;
      case 'a':
        return say(mock.acceptPrompt() ? 'accepted' : 'no prompt pending');
      case 'd':
        return say(mock.declinePrompt() ? 'declined' : 'no prompt pending');
      case 'p':
        return say(mock.currentPin() ? `PIN on the TV: ${mock.currentPin()}` : 'no PIN shown');
      case 'v+':
        return mock.pressRemote('VOLUMEUP');
      case 'v-':
        return mock.pressRemote('VOLUMEDOWN');
      case 'm':
        return mock.pressRemote('MUTE');
      case 'c+':
        return mock.pressRemote('CHANNELUP');
      case 'c-':
        return mock.pressRemote('CHANNELDOWN');
      case 'f':
        return mock.focusTextField();
      case 'b':
        return mock.blurTextField();
      case 'u':
        return say(argument && mock.uninstallApp(argument) ? `uninstalled ${argument}` : 'usage: u <appId of a launch point>');
      case 'off':
        return mock.powerOff();
      case 'on':
        return say(mock.wake('api') ? 'awake' : 'already on');
      case 's':
        return say(JSON.stringify(mock.snapshot(), null, 2).replaceAll('\n', '\n  '));
      case 'e':
        return mock.events.slice(-20).forEach((event) => say(formatEvent(event)));
      case 'q':
        return void stop();
      default:
        return say(`unknown command ${command}`);
    }
  });
}

main().catch((error) => {
  // Exit once the message is written: stderr to a pipe is asynchronous on macOS.
  process.stderr.write(`mock TV failed: ${error.message}\n`, () => process.exit(1));
});
