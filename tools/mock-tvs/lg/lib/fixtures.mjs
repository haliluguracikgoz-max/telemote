// Loads shared/protocol-fixtures/lg/*.json. The fixtures are the single source of truth for the
// mock's static TV data (hello, system info, launch points, apps, inputs, channels, ...), so the
// mock and the Swift/Kotlin tests can never drift apart.

import { readdirSync, readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

export const FIXTURE_DIR = resolve(dirname(fileURLToPath(import.meta.url)), '../../../../shared/protocol-fixtures/lg');
export const FIXTURE_SCHEMA = 'telemote.protocol-fixture/1';

// Redacted values used throughout the fixtures (see the fixture README).
export const FIXTURE_HOST = '192.168.1.50';
export const FIXTURE_WS_PORT = 3000;
export const FIXTURE_WSS_PORT = 3001;
export const FIXTURE_CLIENT_KEY = '00112233445566778899aabbccddeeff';

export function loadFixtures(dir = FIXTURE_DIR) {
  const files = {};
  for (const name of readdirSync(dir).filter((f) => f.endsWith('.json')).sort()) {
    files[name] = JSON.parse(readFileSync(join(dir, name), 'utf8'));
  }
  return files;
}

export function getCase(fixtures, file, name) {
  const found = fixtures[file]?.cases?.find((c) => c.name === name);
  if (!found) throw new Error(`fixture case ${file} / ${name} not found`);
  return found;
}

/** The JSON frames the TV sends in a case, in order. */
export function tvFrames(fixtureCase) {
  return fixtureCase.steps.filter((s) => s.from === 'tv' && s.json !== undefined).map((s) => s.json);
}

/** Text of a fuzz-messages case (expands a text generator). */
export function fuzzMessageText(fuzzCase) {
  if (typeof fuzzCase.text === 'string') return fuzzCase.text;
  const g = fuzzCase.generator;
  if (g && typeof g.repeat === 'string') return `${g.prefix ?? ''}${g.repeat.repeat(g.count)}${g.suffix ?? ''}`;
  throw new Error(`fuzz case ${fuzzCase.name} has no text`);
}

/** Bytes of a fuzz-frames case (expands a frame generator). */
export function fuzzFrameBytes(fuzzCase) {
  if (typeof fuzzCase.hex === 'string') return Buffer.from(fuzzCase.hex, 'hex');
  const g = fuzzCase.generator;
  if (g && typeof g.header === 'string') {
    return Buffer.concat([Buffer.from(g.header, 'hex'), Buffer.alloc(g.payloadLength, Buffer.from(g.payloadByte, 'hex')[0])]);
  }
  throw new Error(`fuzz case ${fuzzCase.name} has no bytes`);
}

/** Static TV data for the mock, taken from the fixture cases. */
export function buildStaticData(fixtures) {
  const tv = (file, name, index = 0) => {
    const frame = tvFrames(getCase(fixtures, file, name))[index];
    if (!frame) throw new Error(`fixture case ${file} / ${name} has no TV frame ${index}`);
    return structuredClone(frame);
  };
  return {
    manifest: structuredClone(fixtures['manifest.json'].manifest),
    hello: {
      webos26: tv('handshake.json', 'hello.webos26').payload,
      webos6: tv('handshake.json', 'hello.webos6').payload,
      legacy: tv('handshake.json', 'hello.legacy').payload,
    },
    systemInfoWebos26: tv('handshake.json', 'getSystemInfo.before-register').payload,
    launchPoints: tv('ssap-apps.json', 'listLaunchPoints').payload.launchPoints,
    apps: tv('ssap-apps.json', 'listApps').payload.apps,
    inputs: tv('ssap-tv.json', 'getExternalInputList').payload.devices,
    channels: tv('ssap-tv.json', 'getChannelList').payload.channelList,
    currentChannel: tv('ssap-tv.json', 'getCurrentChannel').payload,
    networkInfo: tv('ssap-system.json', 'getinfo').payload,
    services: tv('ssap-system.json', 'getServiceList').payload.services,
    keyboardFocus: tv('ssap-ime.json', 'registerRemoteKeyboard', 1).payload,
    fuzzMessages: fixtures['fuzz-messages.json'].cases,
    fuzzFrames: fixtures['fuzz-frames.json'].cases,
  };
}
