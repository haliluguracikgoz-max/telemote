#!/usr/bin/env node
// Roku ECP mock TV for Telemote. Node >= 22, no dependencies. See README.md in this folder.
//   node tools/mock-tvs/roku/server.mjs --profile tv --mode limited
import { parseArgs } from 'node:util';
import { startMockRoku } from './lib/mock.mjs';
import { LIMITED_POLICIES, MODES, STANDBY_POWER_MODES } from './lib/ecp.mjs';

const USAGE = `Usage: node tools/mock-tvs/roku/server.mjs [options]

  --host <ip>                 HTTP bind address (default 127.0.0.1; 0.0.0.0 to reach it from a phone)
  --port <n>                  ECP HTTP port (default 8060)
  --profile tv|stick          Roku TV (inputs, tuner, volume, power) or streaming stick (default tv)
  --mode <mode>               Control by mobile apps: ${MODES.join(' | ')} (default enabled)
  --limited-policy <p>        strict = only device-info and active-app answer in Limited (seen on
                              Roku OS 16.0.4); roku-doc = also app launches and Lit_ text, as Roku's
                              support article describes (default strict)
  --power on|standby|deep     Initial power state (default on)
  --fast-tv-start on|off      off: PowerOff turns the network off (deep standby) (default on)
  --deep-standby-delay-ms <n> Delay before deep standby when Fast TV start is off (default 0)
  --standby-power-mode <m>    power-mode reported in standby: ${STANDBY_POWER_MODES.join(' | ')} (default Ready;
                              only Ready is observed, the others are hypothetical)
  --no-ecp-setting-mode       Omit <ecp-setting-mode> from device-info (older firmware)
  --allow-hostnames           Accept Host headers that are names (real devices answer 403)
  --latency-ms <n>            Delay every ECP response (default 0)
  --ssdp-port <n>|off         UDP port for M-SEARCH (default 1900; 0 = ephemeral)
  --ssdp-host <ip>            UDP bind address (default: --host)
  --ssdp-multicast            Also join 239.255.255.250 (needs --ssdp-host 0.0.0.0 --ssdp-port 1900)
  --advertise-host <ip>       Address put in the SSDP LOCATION header (default: bind address)
  --wol-port <n>|off          UDP port for Wake-on-LAN magic packets (default off)
  --quiet                     No per-request log lines
  --help                      This text

Test control (not part of ECP): GET /__mock/state, POST /__mock/set?mode=limited&power=standby...,
POST /__mock/reset?profile=stick, GET|DELETE /__mock/log.`;

function portOption(value, fallback) {
  if (value === undefined) return fallback;
  if (value === 'off') return null;
  const n = Number(value);
  if (!Number.isInteger(n) || n < 0 || n > 65535) throw new Error(`invalid port: ${value}`);
  return n;
}

async function main() {
  const { values } = parseArgs({
    options: {
      host: { type: 'string' },
      port: { type: 'string' },
      profile: { type: 'string' },
      mode: { type: 'string' },
      'limited-policy': { type: 'string' },
      power: { type: 'string' },
      'fast-tv-start': { type: 'string' },
      'deep-standby-delay-ms': { type: 'string' },
      'standby-power-mode': { type: 'string' },
      'no-ecp-setting-mode': { type: 'boolean' },
      'allow-hostnames': { type: 'boolean' },
      'latency-ms': { type: 'string' },
      'ssdp-port': { type: 'string' },
      'ssdp-host': { type: 'string' },
      'ssdp-multicast': { type: 'boolean' },
      'advertise-host': { type: 'string' },
      'wol-port': { type: 'string' },
      quiet: { type: 'boolean' },
      help: { type: 'boolean' },
    },
    strict: true,
  });
  if (values.help) {
    console.log(USAGE);
    return;
  }
  if (values['limited-policy'] && !LIMITED_POLICIES.includes(values['limited-policy'])) {
    throw new Error(`--limited-policy must be one of ${LIMITED_POLICIES.join(', ')}`);
  }
  const mock = await startMockRoku({
    host: values.host ?? '127.0.0.1',
    port: portOption(values.port, 8060) ?? 8060,
    profile: values.profile ?? 'tv',
    mode: values.mode ?? 'enabled',
    limitedPolicy: values['limited-policy'] ?? 'strict',
    power: values.power ?? 'on',
    fastTvStart: values['fast-tv-start'] ?? 'on',
    deepStandbyDelayMs: Number(values['deep-standby-delay-ms'] ?? 0),
    standbyPowerMode: values['standby-power-mode'] ?? null,
    ecpSettingModeField: !values['no-ecp-setting-mode'],
    allowHostnames: Boolean(values['allow-hostnames']),
    latencyMs: Number(values['latency-ms'] ?? 0),
    ssdpPort: portOption(values['ssdp-port'], 1900),
    ssdpHost: values['ssdp-host'],
    ssdpMulticast: Boolean(values['ssdp-multicast']),
    advertiseHost: values['advertise-host'] ?? null,
    wolPort: portOption(values['wol-port'], null),
    quiet: Boolean(values.quiet),
  });
  const s = mock.roku.snapshot();
  console.log(`[roku-mock] ${s.profile} (Roku OS ${s.softwareVersion}) mode=${s.mode} power=${s.power} ECP on ${mock.baseUrl}/`);
  console.log(`[roku-mock] SSDP: ${mock.ssdpPort === null ? 'off' : `UDP ${mock.ssdpPort}`}, Wake-on-LAN: ${mock.wolPort === null ? 'off' : `UDP ${mock.wolPort}`}`);
  console.log('[roku-mock] Ctrl+C to stop.');
  const stop = async () => {
    await mock.close();
    process.exit(0);
  };
  process.on('SIGINT', stop);
  process.on('SIGTERM', stop);
}

main().catch((error) => {
  console.error(`[roku-mock] ${error.message}`);
  console.error(USAGE);
  process.exit(2);
});
