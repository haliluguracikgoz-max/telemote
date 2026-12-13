#!/usr/bin/env node
// End-to-end self-test of the Android TV mock, the reference client and the fixtures.
// Everything runs on 127.0.0.1 with ephemeral ports; nothing on the network is contacted.
// Usage: node tools/mock-tvs/androidtv/selftest.mjs
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import path from 'node:path';
import os from 'node:os';
import tls from 'node:tls';
import { spawnSync } from 'node:child_process';
import { readFileSync, mkdtempSync, rmSync } from 'node:fs';
import { FIXTURES_DIR, CERTS_DIR, MOCK_DIR } from './lib/paths.mjs';
import { FrameDecoder, frame } from './lib/framing.mjs';
import { toJsonView, fromJsonView, encodeMessage } from './lib/protobuf.mjs';
import { buildClientCertificate, parseCertificate } from './lib/x509.mjs';
import {
  computeAlpha, secretForCode, parseCode, rsaPublicNumbersFromCertificate, rsaPublicNumbersFromCertificateDer,
  hexStringStyleSecret,
} from './lib/pairing-secret.mjs';
import { MockTv, spkiFingerprint } from './lib/mock-tv.mjs';
import { pair, pairWithRawSecret, RemoteClient, connectTls, DEFAULT_CLIENT_FEATURES } from './lib/client.mjs';
import * as P from './lib/protocol.mjs';

const fixture = (rel) => JSON.parse(readFileSync(path.join(FIXTURES_DIR, rel), 'utf8'));
const certPem = (name) => readFileSync(path.join(CERTS_DIR, `${name}.cert.pem`), 'utf8');
const keyPem = (name) => readFileSync(path.join(CERTS_DIR, `${name}.TEST-ONLY.key.pem`), 'utf8');
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const b = (hex) => Buffer.from(hex, 'hex');

const pairingFx = fixture('pairing/messages.json');
const controlFx = fixture('control/messages.json');
const vectorsFx = fixture('pairing-secret-vectors.json');
const byId = (fx, id) => {
  const m = fx.messages.find((x) => x.id === id);
  if (!m) throw new Error(`fixture ${id} missing`);
  return m;
};

const results = [];
async function step(name, fn) {
  const t0 = Date.now();
  try {
    await fn();
    results.push({ name, ok: true });
    console.log(`ok    ${name} (${Date.now() - t0} ms)`);
  } catch (err) {
    results.push({ name, ok: false });
    console.log(`FAIL  ${name}\n      ${String(err.stack ?? err).split('\n').join('\n      ')}`);
  }
}

/** Throwaway client identity built like the app builds it. */
function throwawayIdentity(commonName = 'Telemote') {
  const { privateKey } = crypto.generateKeyPairSync('rsa', { modulusLength: 2048, publicExponent: 65537 });
  const serial = crypto.randomBytes(16);
  serial[0] &= 0x7f;
  if (serial[0] === 0) serial[0] = 1;
  const notBefore = new Date(Date.now() - 24 * 3600 * 1000);
  notBefore.setUTCMilliseconds(0);
  const notAfter = new Date(notBefore);
  notAfter.setUTCFullYear(notAfter.getUTCFullYear() + 20);
  const cert = buildClientCertificate({ privateKey, commonName, serialNumber: serial, notBefore, notAfter });
  return { keyPem: privateKey.export({ type: 'pkcs8', format: 'pem' }), certPem: cert.pem, cert, serial };
}

function newMock(extra = {}) {
  return new MockTv({
    keyPem: keyPem('server-a'), certPem: certPem('server-a'), pairingPort: 0, remotePort: 0,
    pingIntervalMs: 100, ...extra,
  });
}

// ====================================================================== offline checks

await step('proto files parse; field numbers as documented', () => {
  const outer = P.schema.message(P.OUTER_MESSAGE);
  assert.deepEqual(outer.fields.map((f) => [f.name, f.number]), [
    ['protocol_version', 1], ['status', 2], ['pairing_request', 10], ['pairing_request_ack', 11], ['options', 20],
    ['configuration', 30], ['configuration_ack', 31], ['secret', 40], ['secret_ack', 41],
  ]);
  const remote = P.schema.message(P.REMOTE_MESSAGE);
  assert.deepEqual(remote.fields.map((f) => [f.name, f.number]), [
    ['remote_configure', 1], ['remote_set_active', 2], ['remote_error', 3], ['remote_ping_request', 8],
    ['remote_ping_response', 9], ['remote_key_inject', 10], ['remote_ime_key_inject', 20], ['remote_ime_batch_edit', 21],
    ['remote_ime_show_request', 22], ['remote_voice_begin', 30], ['remote_voice_payload', 31], ['remote_voice_end', 32],
    ['remote_start', 40], ['remote_set_volume_level', 50], ['remote_adjust_volume_level', 51],
    ['remote_set_preferred_audio_device', 60], ['remote_reset_preferred_audio_device', 61], ['remote_app_link_launch_request', 90],
  ]);
  assert.equal(P.schema.enumType('remote.RemoteKeyCode').values.size, 305);
  assert.equal(P.TV_KEYS.size, 68);
});

await step('generated fixtures are up to date (gen-fixtures.mjs --check)', () => {
  const r = spawnSync(process.execPath, [path.join(MOCK_DIR, 'gen-fixtures.mjs'), '--check'], { encoding: 'utf8' });
  assert.equal(r.status, 0, r.stdout + r.stderr);
});

await step('pairing and control fixtures: decode, re-encode, frame', () => {
  for (const [fx, type] of [[pairingFx, P.OUTER_MESSAGE], [controlFx, P.REMOTE_MESSAGE]]) {
    for (const m of fx.messages) {
      const payload = b(m.payload_hex);
      const decoded = type === P.OUTER_MESSAGE ? P.decodeOuter(payload) : P.decodeRemote(payload);
      assert.deepEqual(toJsonView(decoded), m.decoded, m.id);
      const reencoded = encodeMessage(P.schema, type, fromJsonView(P.schema, type, m.decoded));
      assert.equal(reencoded.equals(payload), m.roundtrip, `${m.id} roundtrip flag`);
      assert.equal(frame(payload).toString('hex'), m.frame_hex, m.id);
      assert.equal(Buffer.from(m.frame_base64, 'base64').toString('hex'), m.frame_hex, m.id);
    }
  }
  const big = controlFx.large_messages[0];
  const f = frame(P.encodeRemote(P.clientRemote.voicePayload(big.build.session_id, Buffer.alloc(big.build.samples_length))));
  assert.equal(f.length, big.frame_length);
  assert.equal(f.subarray(0, 16).toString('hex'), big.frame_prefix_hex);
  assert.equal(crypto.createHash('sha256').update(f).digest('hex'), big.frame_sha256_hex);
});

await step('key table: 68 injectable keys, frames decode back', () => {
  const k = fixture('control/keys.json');
  assert.equal(k.count, 68);
  for (const key of k.keys) {
    for (const [field, dir] of [['short_frame_hex', 'SHORT'], ['start_long_frame_hex', 'START_LONG'], ['end_long_frame_hex', 'END_LONG']]) {
      const [payload] = new FrameDecoder().push(b(key[field]));
      assert.deepEqual(P.decodeRemote(payload).remote_key_inject, { key_code: key.key, direction: dir });
    }
  }
});

await step('framing: split streams yield the expected payloads', () => {
  for (const s of fixture('framing/streams.json').streams) {
    const dec = new FrameDecoder();
    const got = [];
    for (const chunk of s.chunks_hex) got.push(...dec.push(b(chunk)).map((p) => p.toString('hex')));
    assert.deepEqual(got, s.expected_payloads_hex, s.id);
    assert.equal(dec.bufferedBytes, 0, s.id);
  }
});

await step('malformed input: every case behaves as the fixture says', () => {
  const fz = fixture('fuzz/malformed.json');
  for (const c of fz.cases) {
    const bytes = b(c.bytes_hex);
    if (c.layer === 'frame') {
      const dec = new FrameDecoder({ maxFrameSize: fz.max_frame_size });
      let outcome;
      let payloads = [];
      try {
        payloads = dec.push(bytes);
        outcome = payloads.length ? 'ok' : 'need_more_data';
      } catch {
        outcome = 'frame_error';
      }
      assert.equal(outcome, c.expect, c.id);
      if (c.expected_payloads_hex) assert.deepEqual(payloads.map((p) => p.toString('hex')), c.expected_payloads_hex, c.id);
      continue;
    }
    let outcome;
    let decoded;
    try {
      decoded = c.message_type === P.OUTER_MESSAGE ? P.decodeOuter(bytes) : P.decodeRemote(bytes);
      outcome = 'ok';
    } catch (err) {
      outcome = 'decode_error';
      assert.equal(err.code, c.error_code, c.id);
    }
    assert.equal(outcome, c.expect === 'semantic_error' ? 'ok' : c.expect, c.id);
    if (decoded) assert.deepEqual(toJsonView(decoded), c.decoded, c.id);
  }
  // Semantic checks the fixture describes.
  const dup = P.decodeRemote(b(fz.cases.find((c) => c.id === 'remote_duplicate_message_field_merges').bytes_hex));
  assert.deepEqual(dup.remote_key_inject, { key_code: 'KEYCODE_DPAD_DOWN', direction: 'SHORT' });
  const neg = P.decodeRemote(b(fz.cases.find((c) => c.id === 'remote_negative_ping_val1').bytes_hex));
  assert.equal(P.encodeRemote(P.clientRemote.pingResponse(neg.remote_ping_request.val1)).toString('hex'), byId(controlFx, 'c2tv_ping_response_negative').payload_hex);
});

await step('real-device captures decode with the ported schema', () => {
  for (const c of fixture('real-device-captures.json').captures) {
    const payload = b(c.payload_hex);
    const decoded = c.port === 6467 ? P.decodeOuter(payload, { partial: true }) : P.decodeRemote(payload);
    assert.deepEqual(toJsonView(decoded), c.decoded, c.id);
    if (c.length_prefix_in_source !== undefined) assert.equal(c.length_prefix_in_source, payload.length, c.id);
  }
});

await step('pairing-secret vectors: recomputed from the embedded certificates', () => {
  for (const v of vectorsFx.vectors) {
    const clientCertDer = Buffer.from(v.client_certificate_der_base64, 'base64');
    const serverCertDer = Buffer.from(v.server_certificate_der_base64, 'base64');
    for (const reader of [rsaPublicNumbersFromCertificate, rsaPublicNumbersFromCertificateDer]) {
      assert.equal(reader(clientCertDer).modulus.toString('hex'), v.client_modulus_hex);
      assert.equal(reader(clientCertDer).exponent.toString('hex'), v.client_exponent_hex);
      assert.equal(reader(serverCertDer).modulus.toString('hex'), v.server_modulus_hex);
      assert.equal(reader(serverCertDer).exponent.toString('hex'), v.server_exponent_hex);
    }
    // Hash the documented byte strings directly (no certificate parsing at all).
    const manual = crypto.createHash('sha256')
      .update(b(v.client_modulus_hex)).update(b(v.client_exponent_hex))
      .update(b(v.server_modulus_hex)).update(b(v.server_exponent_hex))
      .update(b(v.nonce_hex)).digest('hex');
    assert.equal(manual, v.secret_hex, v.id);
    assert.equal(computeAlpha({ clientCertDer, serverCertDer, nonce: b(v.nonce_hex) }).toString('hex'), v.secret_hex, v.id);
    const { secret, checkByte } = secretForCode({ clientCertDer, serverCertDer, code: v.code });
    assert.equal(secret.toString('hex'), v.secret_hex, v.id);
    assert.equal(checkByte, parseInt(v.check_byte_hex, 16));
    assert.equal(secret[0], checkByte);
    assert.equal(v.code.slice(2).toLowerCase(), v.nonce_hex);
    assert.equal(frame(P.encodeOuter(P.clientPairing.secret(secret))).toString('hex'), v.secret_frame_hex);
  }
  const certs = { 'client-a': certPem('client-a'), 'server-a': certPem('server-a') };
  for (const ic of vectorsFx.invalid_codes) {
    assert.throws(() => {
      if (ic.certificates) {
        secretForCode({ clientCertDer: new crypto.X509Certificate(certs[ic.certificates[0]]).raw, serverCertDer: new crypto.X509Certificate(certs[ic.certificates[1]]).raw, code: ic.code });
      } else parseCode(ic.code);
    }, (err) => err.code === ic.error, JSON.stringify(ic.code));
  }
  const edge = vectorsFx.vectors.find((v) => v.id.startsWith('edge_'));
  assert.notEqual(edge.hex_string_algorithm_secret_hex, edge.secret_hex);
});

await step('client certificate vector: rebuilt byte for byte; valid X.509', () => {
  const v = fixture('client-certificate-vector.json');
  const privateKey = crypto.createPrivateKey({ key: Buffer.from(v.private_key_pkcs1_der_base64, 'base64'), format: 'der', type: 'pkcs1' });
  const built = buildClientCertificate({
    privateKey, commonName: v.common_name, serialNumber: b(v.serial_number_hex),
    notBefore: new Date(v.not_before), notAfter: new Date(v.not_after),
  });
  assert.equal(built.tbs.toString('base64'), v.tbs_certificate_der_base64);
  assert.equal(built.signature.toString('base64'), v.signature_base64);
  assert.equal(built.der.toString('base64'), v.certificate_der_base64);
  assert.equal(built.pkcs1PublicKey.toString('base64'), v.public_key_pkcs1_der_base64);
  const x = new crypto.X509Certificate(built.der);
  assert.ok(x.verify(x.publicKey), 'self-signature verifies');
  assert.equal(x.subject, `CN=${v.common_name}`);
  assert.equal(x.serialNumber.toLowerCase(), v.serial_number_hex);
  const parsed = parseCertificate(built.der);
  assert.equal(parsed.version, 3);
  assert.equal(parsed.hasExtensions, false);
  assert.equal(parsed.signatureAlgorithm, '1.2.840.113549.1.1.11');
  assert.equal(readFileSync(path.join(CERTS_DIR, 'client-a.cert.pem'), 'utf8'), built.pem);
});

await step('throwaway client certificate (built like the app does) is valid', () => {
  const id = throwawayIdentity('Telemote');
  const x = new crypto.X509Certificate(id.certPem);
  assert.ok(x.verify(x.publicKey));
  assert.ok(x.checkPrivateKey(crypto.createPrivateKey(id.keyPem)));
  assert.equal(x.publicKey.asymmetricKeyDetails.modulusLength, 2048);
  assert.equal(x.publicKey.asymmetricKeyDetails.publicExponent, 65537n);
  assert.ok(new Date(x.validFrom) < new Date() && new Date(x.validTo) > new Date());
});

// ====================================================================== live TLS: pairing

const mock = newMock({ nonce: b(vectorsFx.vectors[0].nonce_hex), currentApp: 'com.google.android.youtube.tv' });
await mock.start();
const host = '127.0.0.1';

await step('pairing over TLS reproduces the fixture frames byte for byte', async () => {
  const record = [];
  let shownCode = null;
  mock.once('pairing-code', (e) => { shownCode = e.code; });
  const res = await pair({
    host, port: mock.pairingPort, keyPem: keyPem('client-a'), certPem: certPem('client-a'), clientName: 'Telemote', record,
    getCode: async () => shownCode,
  });
  assert.equal(shownCode, vectorsFx.vectors[0].code);
  assert.equal(res.secret.toString('hex'), vectorsFx.vectors[0].secret_hex);
  assert.ok(res.ackEchoesSecret);
  const sent = record.filter((r) => r.direction === 'client_to_tv').map((r) => r.payload_hex);
  const received = record.filter((r) => r.direction === 'tv_to_client').map((r) => r.payload_hex);
  assert.deepEqual(sent, ['c2tv_pairing_request', 'c2tv_options', 'c2tv_configuration', 'c2tv_secret'].map((id) => byId(pairingFx, id).payload_hex));
  assert.deepEqual(received, ['tv2c_pairing_request_ack', 'tv2c_options', 'tv2c_configuration_ack', 'tv2c_secret_ack'].map((id) => byId(pairingFx, id).payload_hex));
  assert.ok(mock.paired.has(spkiFingerprint(new crypto.X509Certificate(certPem('client-a')).raw)));
});

await step('Node getPeerCertificate() strings: hex-string algorithm agrees for 2048-bit/65537 keys', async () => {
  const socket = await connectTls({ host, port: mock.pairingPort, keyPem: keyPem('client-a'), certPem: certPem('client-a') });
  const own = socket.getCertificate();
  const peer = socket.getPeerCertificate();
  socket.destroy();
  assert.match(peer.exponent, /^0x[0-9a-f]+$/i, `exponent format ${peer.exponent}`);
  const s = hexStringStyleSecret({ clientCert: own, serverCert: peer, code: vectorsFx.vectors[0].code });
  assert.equal(s.toString('hex'), vectorsFx.vectors[0].secret_hex);
});

await step('pairing with a throwaway identity: typo refused locally, then paired', async () => {
  const id = throwawayIdentity();
  let real = null;
  const secretsSeen = [];
  const onMsg = (e) => { if (e.message.secret) secretsSeen.push(e.message.secret.secret); };
  mock.on('pairing-message', onMsg);
  const codeEvent = mock.waitFor('pairing-code');
  const attempts = [];
  const pairing = pair({
    host, port: mock.pairingPort, keyPem: id.keyPem, certPem: id.certPem,
    getCode: async ({ attempt }) => {
      real ??= (await codeEvent).code;
      attempts.push(attempt);
      if (attempt === 1) {
        const wrongCheck = ((parseInt(real.slice(0, 2), 16) + 1) & 0xff).toString(16).padStart(2, '0');
        return `${wrongCheck}${real.slice(2)}`; // typo in the first two digits
      }
      return real.toLowerCase();
    },
  });
  const res = await pairing;
  mock.off('pairing-message', onMsg);
  assert.deepEqual(attempts, [1, 2]);
  assert.equal(secretsSeen.length, 1, 'only the corrected code reaches the TV');
  assert.ok(res.ackEchoesSecret);
  assert.ok(mock.paired.has(spkiFingerprint(new crypto.X509Certificate(id.certPem).raw)));
});

await step('wrong secret: TV answers STATUS_BAD_SECRET and closes', async () => {
  const id = throwawayIdentity();
  const failed = mock.waitFor('pairing-failed');
  const messages = await pairWithRawSecret({ host, port: mock.pairingPort, keyPem: id.keyPem, certPem: id.certPem, secret: crypto.randomBytes(32) });
  assert.equal(messages.at(-1).status, 'STATUS_BAD_SECRET');
  assert.equal((await failed).status, 'STATUS_BAD_SECRET');
  assert.ok(!mock.paired.has(spkiFingerprint(new crypto.X509Certificate(id.certPem).raw)));
});

await step('pairing port: garbage and wrong order are answered with STATUS_ERROR', async () => {
  const id = throwawayIdentity();
  for (const bytes of [frame(b('0001')), frame(P.encodeOuter(P.clientPairing.options()))]) {
    const socket = await connectTls({ host, port: mock.pairingPort, keyPem: id.keyPem, certPem: id.certPem });
    const dec = new FrameDecoder();
    const got = [];
    socket.on('data', (d) => got.push(...dec.push(d)));
    const closed = new Promise((r) => socket.on('close', r));
    socket.on('error', () => {});
    socket.write(bytes);
    await closed;
    assert.equal(got.length, 1);
    assert.equal(P.decodeOuter(got[0]).status, 'STATUS_ERROR');
  }
});

// ====================================================================== live TLS: control

const clientA = { host, keyPem: keyPem('client-a'), certPem: certPem('client-a') };

await step('control handshake reproduces the fixture frames byte for byte', async () => {
  const record = [];
  const rc = new RemoteClient({ ...clientA, port: mock.remotePort, record });
  const pong = mock.waitFor('pong');
  await rc.connect();
  await pong;
  rc.close();
  await rc.closed;
  const sent = record.filter((r) => r.direction === 'client_to_tv').map((r) => r.payload_hex);
  const received = record.filter((r) => r.direction === 'tv_to_client').map((r) => r.payload_hex);
  const ids = (list) => list.map((id) => byId(controlFx, id).payload_hex);
  assert.deepEqual(sent.slice(0, 4), ids(['c2tv_configure', 'c2tv_configure', 'c2tv_set_active', 'c2tv_ping_response']));
  assert.deepEqual(received.slice(0, 7), ids(['tv2c_configure', 'tv2c_configure_features_only', 'tv2c_set_active', 'tv2c_start_on', 'tv2c_volume', 'tv2c_ime_key_inject_app', 'tv2c_ping_request']));
  assert.equal(rc.activeFeatures, DEFAULT_CLIENT_FEATURES);
  assert.equal(rc.currentApp, 'com.google.android.youtube.tv');
  assert.deepEqual(rc.volume, { level: 10, max: 100, muted: false });
});

const rc = new RemoteClient({ ...clientA, port: mock.remotePort, pinnedServerSpkiSha256: spkiFingerprint(new crypto.X509Certificate(certPem('server-a')).raw) });
await rc.connect();

await step('keys: short press, long press, unknown key dropped, stray release', async () => {
  let e = mock.waitFor('key', (x) => x.key === 'KEYCODE_DPAD_UP');
  rc.sendKey('DPAD_UP');
  assert.equal((await e).direction, 'SHORT');
  e = mock.waitFor('key', (x) => x.key === 'KEYCODE_DPAD_CENTER' && x.direction === 'END_LONG');
  await rc.longPress('DPAD_CENTER', 150);
  assert.ok((await e).heldMs >= 100);
  e = mock.waitFor('key-dropped');
  rc.sendKey('KEYCODE_TV_INPUT');
  assert.equal((await e).key, 'KEYCODE_TV_INPUT');
  e = mock.waitFor('key-release-without-press');
  rc.sendKey('KEYCODE_BACK', 'END_LONG');
  assert.equal((await e).key, 'KEYCODE_BACK');
});

await step('power and volume: key effects come back as remote_start / volume reports', async () => {
  let v = new Promise((r) => rc.once('volume', r));
  rc.sendKey('VOLUME_UP');
  assert.equal((await v).level, 11);
  v = new Promise((r) => rc.once('volume', r));
  rc.sendKey('VOLUME_MUTE');
  assert.equal((await v).muted, true);
  let p = new Promise((r) => rc.once('power', r));
  rc.sendKey('POWER');
  assert.equal(await p, false);
  p = new Promise((r) => rc.once('power', r));
  rc.sendKey('POWER');
  assert.equal(await p, true);
});

await step('IME: text goes in with key-inject counters; decoy counters are ignored', async () => {
  const focus = new Promise((r) => rc.once('ime-focus', r));
  mock.showTextField('Search');
  await focus;
  await sleep(50); // let the decoy batch edit arrive too
  let echo = new Promise((r) => rc.once('ime-text', r));
  rc.sendText('stranger');
  assert.equal(await echo, 'stranger');
  echo = new Promise((r) => rc.once('ime-text', r));
  rc.sendText(' things Şeker 🍬');
  assert.equal(await echo, 'stranger things Şeker 🍬');
  const ignored = mock.waitFor('ime-ignored');
  rc.channel.send(P.clientRemote.imeBatchEdit({ imeCounter: 1, fieldCounter: 3, text: 'x' })); // the TV's batch-edit values
  assert.equal((await ignored).reason, 'stale counters');
  assert.equal(mock.tv.textField.value, 'stranger things Şeker 🍬');
});

await step('app links: deep link and market link switch the current app; unknown link does nothing', async () => {
  let app = new Promise((r) => rc.once('app', r));
  rc.launchApp('https://www.netflix.com/title/80057281');
  assert.equal(await app, 'com.netflix.ninja');
  app = new Promise((r) => rc.once('app', r));
  rc.launchApp('market://launch?id=com.example.tvapp');
  assert.equal(await app, 'com.example.tvapp');
  const unresolved = mock.waitFor('app-link-unresolved');
  rc.launchApp('https://example.com/nothing');
  assert.equal((await unresolved).link, 'https://example.com/nothing');
  app = new Promise((r) => rc.once('app', r));
  rc.sendKey('HOME');
  assert.equal(await app, 'com.google.android.apps.tv.launcherx');
});

await step('voice: SEARCH opens a session; 20480-byte chunks; end of speech; end', async () => {
  const vc = new RemoteClient({ ...clientA, port: mock.remotePort, features: DEFAULT_CLIENT_FEATURES | P.Feature.VOICE });
  await vc.connect();
  assert.ok(vc.activeFeatures & P.Feature.VOICE);
  const sessionId = await vc.startVoice();
  await mock.waitFor('voice-begin');
  const eos = new Promise((r) => vc.once('voice-end-of-speech', r));
  vc.sendVoice(sessionId, Buffer.alloc(16000 * 3)); // 3 s of silence at 8 kHz, 16-bit
  assert.equal(await eos, sessionId);
  const ended = mock.waitFor('voice-end');
  vc.endVoice(sessionId);
  const e = await ended;
  assert.equal(e.chunks, 3);
  assert.equal(e.bytes, 3 * 20480);
  assert.ok(!mock.events.some((x) => x.type === 'voice-chunk-size-warning'));
  // Ending before the TV reports end of speech cancels the search.
  const s2 = await vc.startVoice();
  vc.sendVoice(s2, Buffer.alloc(100));
  const cancelled = mock.waitFor('voice-cancelled');
  vc.endVoice(s2);
  assert.equal((await cancelled).sessionId, s2);
  vc.close();
  await vc.closed;
});

await step('without VOICE, SEARCH opens the search field instead of a voice session', async () => {
  const shown = mock.waitFor('text-field-shown');
  await assert.rejects(rc.startVoice(300), /no remote_voice_begin/);
  await shown;
});

await step('unpaired client is refused on the remote port', async () => {
  const id = throwawayIdentity();
  const rejected = mock.waitFor('remote-client-rejected');
  const stranger = new RemoteClient({ host, port: mock.remotePort, keyPem: id.keyPem, certPem: id.certPem });
  await assert.rejects(stranger.connect(2000));
  await rejected;
});

await step('TOFU pin mismatch is detected by the client', async () => {
  const wrongPin = new RemoteClient({ ...clientA, port: mock.remotePort, pinnedServerSpkiSha256: '00'.repeat(32) });
  await assert.rejects(wrongPin.connect(), /pin mismatch/);
});

await step('unanswered pings: the TV closes the connection after 3 misses', async () => {
  const silent = new RemoteClient({ ...clientA, port: mock.remotePort, autoPong: false });
  await silent.connect();
  const t0 = Date.now();
  const timeout = mock.waitFor('ping-timeout');
  await silent.closed;
  await timeout;
  assert.ok(Date.now() - t0 >= 250, 'closed only after several intervals');
});

await step('malformed frames on the remote port never take the mock down', async () => {
  const fz = fixture('fuzz/malformed.json');
  for (const c of fz.cases.filter((x) => x.message_type !== P.OUTER_MESSAGE)) {
    const conn = new RemoteClient({ ...clientA, port: mock.remotePort });
    await conn.connect();
    conn.writeRaw(c.layer === 'frame' ? b(c.bytes_hex) : frame(b(c.bytes_hex)));
    await sleep(30);
    if ((c.layer === 'frame' && c.expect === 'frame_error') || (c.layer === 'payload' && c.expect === 'decode_error')) {
      await Promise.race([conn.closed, sleep(1000).then(() => { throw new Error(`${c.id}: mock kept the connection`); })]);
    } else {
      conn.close();
      await conn.closed;
    }
  }
  const after = new RemoteClient({ ...clientA, port: mock.remotePort });
  await after.connect();
  after.close();
  await after.closed;
});

rc.close();
await rc.closed;
await mock.stop();

await step('state file keeps pairings across mock restarts', async () => {
  const dir = mkdtempSync(path.join(os.tmpdir(), 'telemote-atv-'));
  try {
    const statePath = path.join(dir, 'state.json');
    const m1 = newMock({ statePath });
    await m1.start();
    const id = throwawayIdentity();
    const code = m1.waitFor('pairing-code');
    await pair({ host, port: m1.pairingPort, keyPem: id.keyPem, certPem: id.certPem, getCode: async () => (await code).code });
    await m1.stop();
    const m2 = newMock({ statePath });
    await m2.start();
    const c = new RemoteClient({ host, port: m2.remotePort, keyPem: id.keyPem, certPem: id.certPem });
    await c.connect();
    c.close();
    await c.closed;
    m2.unpairAll();
    const again = new RemoteClient({ host, port: m2.remotePort, keyPem: id.keyPem, certPem: id.certPem });
    await assert.rejects(again.connect(2000));
    await m2.stop();
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

await step('TLS: the mock negotiates TLS 1.2 and 1.3 with client certificates', async () => {
  const m = newMock();
  await m.start();
  try {
    for (const version of ['TLSv1.2', 'TLSv1.3']) {
      const s = await new Promise((resolve, reject) => {
        const sock = tls.connect({ host, port: m.pairingPort, key: keyPem('client-a'), cert: certPem('client-a'), rejectUnauthorized: false, minVersion: version, maxVersion: version });
        sock.once('secureConnect', () => resolve(sock));
        sock.once('error', reject);
      });
      assert.equal(s.getProtocol(), version);
      s.destroy();
    }
  } finally {
    await m.stop();
  }
});

const failed = results.filter((r) => !r.ok);
console.log(`\n${results.length - failed.length}/${results.length} steps passed`);
process.exit(failed.length ? 1 : 0);
