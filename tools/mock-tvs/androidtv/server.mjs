#!/usr/bin/env node
// Mock Android TV (Remote protocol v2) for manual testing of Telemote. TEST-ONLY.
// Usage: node tools/mock-tvs/androidtv/server.mjs [--help]
import path from 'node:path';
import readline from 'node:readline';
import { readFileSync, existsSync } from 'node:fs';
import { parseArgs } from 'node:util';
import { MockTv, DEFAULT_FEATURES, spkiFingerprint } from './lib/mock-tv.mjs';
import { CERTS_DIR } from './lib/paths.mjs';
import * as P from './lib/protocol.mjs';

const HELP = `Mock Android TV (Android TV Remote protocol v2). TEST-ONLY certificates.

Options:
  --host <ip>              listen address (default 127.0.0.1; 0.0.0.0 exposes the mock on your LAN)
  --pairing-port <n>       pairing service port (default 6467, 0 = any free port)
  --remote-port <n>        remote service port (default 6466, 0 = any free port)
  --cert <name|path>       server identity: server-a (default), server-b, or a path prefix P with
                           P.cert.pem and P.TEST-ONLY.key.pem
  --nonce <4 hex digits>   fixed pairing nonce, so the code is reproducible
  --features <n>           features announced in remote_configure (default ${DEFAULT_FEATURES})
  --no-echo-configure      do not send the second remote_configure before remote_set_active
  --ping-interval <ms>     ping period (default 5000)
  --max-missed-pings <n>   close after n unanswered pings (default 3)
  --power <on|off>         initial power state (default on)
  --volume <n>             initial volume level (default 10)
  --volume-max <n>         volume maximum (default 100; 0 = TV reports no volume)
  --app <package>          initial foreground app
  --state <file>           keep paired client certificates in this JSON file
  --trust-any-client       accept unpaired clients on the remote port
  --lenient                accept key codes outside the TV key table and stale IME counters
  --quiet                  print only READY, the pairing code and errors
  --help

Commands on stdin while running:
  status | power on|off | volume <n> | mute | app <package> | text [label] | hide-text
  error | drop | unpair | quit
`;

const { values: a } = parseArgs({
  options: {
    host: { type: 'string', default: '127.0.0.1' },
    'pairing-port': { type: 'string', default: String(P.PAIRING_PORT) },
    'remote-port': { type: 'string', default: String(P.REMOTE_PORT) },
    cert: { type: 'string', default: 'server-a' },
    nonce: { type: 'string' },
    features: { type: 'string', default: String(DEFAULT_FEATURES) },
    'no-echo-configure': { type: 'boolean', default: false },
    'ping-interval': { type: 'string', default: '5000' },
    'max-missed-pings': { type: 'string', default: '3' },
    power: { type: 'string', default: 'on' },
    volume: { type: 'string', default: '10' },
    'volume-max': { type: 'string', default: '100' },
    app: { type: 'string' },
    state: { type: 'string' },
    'trust-any-client': { type: 'boolean', default: false },
    lenient: { type: 'boolean', default: false },
    quiet: { type: 'boolean', default: false },
    help: { type: 'boolean', default: false },
  },
  strict: true,
});

if (a.help) {
  process.stdout.write(HELP);
  process.exit(0);
}

const int = (name, v, min, max) => {
  const n = Number(v);
  if (!Number.isInteger(n) || n < min || n > max) {
    console.error(`--${name} must be an integer between ${min} and ${max}`);
    process.exit(2);
  }
  return n;
};

const prefix = ['server-a', 'server-b'].includes(a.cert) ? path.join(CERTS_DIR, a.cert) : path.resolve(a.cert);
for (const f of [`${prefix}.cert.pem`, `${prefix}.TEST-ONLY.key.pem`]) {
  if (!existsSync(f)) { console.error(`missing ${f}`); process.exit(2); }
}
if (a.nonce !== undefined && !/^[0-9a-fA-F]{4}$/.test(a.nonce)) {
  console.error('--nonce must be 4 hexadecimal digits');
  process.exit(2);
}
if (a.host !== '127.0.0.1' && a.host !== '::1' && a.host !== 'localhost') {
  console.error(`warning: listening on ${a.host} makes the mock reachable from your network`);
}

const certPem = readFileSync(`${prefix}.cert.pem`, 'utf8');
const quiet = a.quiet;
const tv = new MockTv({
  host: a.host,
  pairingPort: int('pairing-port', a['pairing-port'], 0, 65535),
  remotePort: int('remote-port', a['remote-port'], 0, 65535),
  keyPem: readFileSync(`${prefix}.TEST-ONLY.key.pem`, 'utf8'),
  certPem,
  nonce: a.nonce ? Buffer.from(a.nonce, 'hex') : null,
  features: int('features', a.features, 0, 0x7fffffff),
  echoConfigure: !a['no-echo-configure'],
  pingIntervalMs: int('ping-interval', a['ping-interval'], 50, 600000),
  maxMissedPings: int('max-missed-pings', a['max-missed-pings'], 1, 100),
  power: a.power !== 'off',
  volume: { level: int('volume', a.volume, 0, 1000), max: int('volume-max', a['volume-max'], 0, 1000) },
  currentApp: a.app,
  statePath: a.state,
  trustAnyClient: a['trust-any-client'],
  strictKeyTable: !a.lenient,
  strictImeCounters: !a.lenient,
  log: (line) => { if (!quiet || line.startsWith('PAIRING CODE')) console.log(line); },
});

const NOISY = new Set(['pong', 'remote-message', 'pairing-message']);
tv.on('event', (e) => {
  if (quiet || NOISY.has(e.type)) return;
  const { type, at, ...rest } = e;
  void at;
  console.log(`[${type}] ${Object.keys(rest).length ? JSON.stringify(rest) : ''}`);
});

const ports = await tv.start();
console.log(`READY ${JSON.stringify({ host: a.host, ...ports, serverSpkiSha256: spkiFingerprint(tv.serverCertDer) })}`);

const rl = readline.createInterface({ input: process.stdin });
rl.on('line', (line) => {
  const [cmd, ...args] = line.trim().split(/\s+/);
  switch (cmd) {
    case '': break;
    case 'status':
      console.log(JSON.stringify({ tv: tv.tv, paired: [...tv.paired.values()].map((p) => p.clientName), sessions: tv.sessions.size }));
      break;
    case 'power': tv.setPower(args[0] !== 'off'); break;
    case 'volume': tv.setVolume(Number(args[0])); break;
    case 'mute': tv.setVolume(tv.tv.volume.level, !tv.tv.volume.muted); break;
    case 'app': tv.setCurrentApp(args[0] ?? 'com.google.android.apps.tv.launcherx'); break;
    case 'text': tv.showTextField(args.join(' ') || 'Search'); break;
    case 'hide-text': tv.hideTextField(); break;
    case 'error': tv.sendRemoteError(); break;
    case 'drop': tv.dropRemoteConnections(); break;
    case 'unpair': tv.unpairAll(); break;
    case 'quit': case 'exit': shutdown(); break;
    default: console.log('commands: status | power on|off | volume <n> | mute | app <pkg> | text [label] | hide-text | error | drop | unpair | quit');
  }
});

async function shutdown() {
  rl.close();
  await tv.stop();
  process.exit(0);
}
process.on('SIGINT', shutdown);
process.on('SIGTERM', shutdown);
