// Android TV Remote v2: schema, message helpers and constants shared by the mock, the reference
// client, the fixture generator and the self-test. The schema is read from shared/proto/androidtv.
import path from 'node:path';
import { loadProtoFiles } from './proto-schema.mjs';
import { encodeMessage, decodeMessage } from './protobuf.mjs';
import { PROTO_DIR } from './paths.mjs';

export const schema = loadProtoFiles([
  path.join(PROTO_DIR, 'polo.proto'),
  path.join(PROTO_DIR, 'remotemessage.proto'),
]);

export const OUTER_MESSAGE = 'polo.wire.protobuf.OuterMessage';
export const REMOTE_MESSAGE = 'remote.RemoteMessage';

export const PAIRING_PORT = 6467;
export const REMOTE_PORT = 6466;
export const PROTOCOL_VERSION = 2;

/** Feature bits of RemoteConfigure.code1 / RemoteSetActive.active (names from tronikos/androidtvremote2). */
export const Feature = Object.freeze({
  PING: 1,
  KEY: 2,
  IME: 4,
  VOICE: 8,
  UNKNOWN_1: 16,
  POWER: 32,
  VOLUME: 64,
  APP_LINK: 512,
});

export function featureNames(mask) {
  return Object.entries(Feature).filter(([, bit]) => (mask & bit) !== 0).map(([name]) => name);
}

/**
 * Key codes that the Android TV Remote Service can inject: the KEYS table of AOSP
 * frameworks/base/services/core/jni/com_android_server_tv_TvKeys.h (Apache-2.0). nativeSendKey() in
 * com_android_server_tv_TvUinputBridge.cpp drops every other key code ("Received an unknown keycode").
 */
export const TV_KEYS = Object.freeze(new Set([
  'KEYCODE_VOLUME_DOWN', 'KEYCODE_VOLUME_UP', 'KEYCODE_VOLUME_MUTE', 'KEYCODE_MUTE',
  'KEYCODE_POWER', 'KEYCODE_HOME', 'KEYCODE_BACK',
  'KEYCODE_MEDIA_PLAY_PAUSE', 'KEYCODE_MEDIA_PLAY', 'KEYCODE_MEDIA_PAUSE', 'KEYCODE_MEDIA_NEXT',
  'KEYCODE_MEDIA_PREVIOUS', 'KEYCODE_MEDIA_STOP', 'KEYCODE_MEDIA_RECORD', 'KEYCODE_MEDIA_REWIND',
  'KEYCODE_MEDIA_FAST_FORWARD',
  'KEYCODE_0', 'KEYCODE_1', 'KEYCODE_2', 'KEYCODE_3', 'KEYCODE_4',
  'KEYCODE_5', 'KEYCODE_6', 'KEYCODE_7', 'KEYCODE_8', 'KEYCODE_9',
  'KEYCODE_DEL', 'KEYCODE_ENTER',
  'KEYCODE_CHANNEL_UP', 'KEYCODE_CHANNEL_DOWN',
  'KEYCODE_F1', 'KEYCODE_F2', 'KEYCODE_F3', 'KEYCODE_F4', 'KEYCODE_F5', 'KEYCODE_F6',
  'KEYCODE_F7', 'KEYCODE_F8', 'KEYCODE_F9', 'KEYCODE_F10', 'KEYCODE_F11', 'KEYCODE_F12',
  'KEYCODE_TV', 'KEYCODE_PROG_RED', 'KEYCODE_PROG_GREEN', 'KEYCODE_PROG_YELLOW', 'KEYCODE_PROG_BLUE',
  'KEYCODE_BUTTON_MODE', 'KEYCODE_EXPLORER', 'KEYCODE_MENU', 'KEYCODE_INFO', 'KEYCODE_GUIDE',
  'KEYCODE_TV_TELETEXT', 'KEYCODE_CAPTIONS', 'KEYCODE_DVR', 'KEYCODE_MEDIA_AUDIO_TRACK', 'KEYCODE_SETTINGS',
  'KEYCODE_DPAD_UP', 'KEYCODE_DPAD_DOWN', 'KEYCODE_DPAD_LEFT', 'KEYCODE_DPAD_RIGHT', 'KEYCODE_DPAD_CENTER',
  'KEYCODE_BUTTON_A', 'KEYCODE_BUTTON_B', 'KEYCODE_BUTTON_X', 'KEYCODE_BUTTON_Y',
  'KEYCODE_SEARCH', 'KEYCODE_ASSIST',
]));

const keyEnum = schema.enumType('remote.RemoteKeyCode');

/** Key name ("KEYCODE_HOME", "HOME") or number -> number. */
export function keyCodeNumber(key) {
  if (typeof key === 'number') return key;
  const name = key.startsWith('KEYCODE_') ? key : `KEYCODE_${key}`;
  if (!keyEnum.values.has(name)) throw new Error(`unknown key ${key}`);
  return keyEnum.values.get(name);
}

/** Number -> key name (or the number when it has no name). */
export function keyCodeName(code) {
  if (typeof code === 'string') return code;
  return keyEnum.byNumber.get(code) ?? code;
}

// ---------------------------------------------------------------- pairing (OuterMessage)

export const encodeOuter = (obj) => encodeMessage(schema, OUTER_MESSAGE, obj);
export const decodeOuter = (buf, opts) => decodeMessage(schema, OUTER_MESSAGE, buf, opts);

const ok = (body) => ({ protocol_version: PROTOCOL_VERSION, status: 'STATUS_OK', ...body });
const HEX6 = { type: 'ENCODING_TYPE_HEXADECIMAL', symbol_length: 6 };

/** Messages sent by the client on the pairing port. */
export const clientPairing = {
  pairingRequest: (clientName, serviceName = 'atvremote') =>
    ok({ pairing_request: { service_name: serviceName, client_name: clientName } }),
  options: () => ok({ options: { input_encodings: [HEX6], preferred_role: 'ROLE_TYPE_INPUT' } }),
  configuration: () => ok({ configuration: { encoding: HEX6, client_role: 'ROLE_TYPE_INPUT' } }),
  secret: (secret) => ok({ secret: { secret } }),
};

/** Messages sent by the TV on the pairing port (as observed: see docs/protocols/androidtv.md). */
export const tvPairing = {
  pairingRequestAck: (serverName) => ok({ pairing_request_ack: serverName === undefined ? {} : { server_name: serverName } }),
  options: () => ok({ options: { output_encodings: [HEX6], preferred_role: 'ROLE_TYPE_INPUT' } }),
  configurationAck: () => ok({ configuration_ack: {} }),
  secretAck: (alpha) => ok({ secret_ack: { secret: alpha } }),
  error: (status) => ({ protocol_version: PROTOCOL_VERSION, status }),
};

/** Name of the message carried by an OuterMessage, or null. */
export function outerKind(msg) {
  for (const k of ['pairing_request', 'pairing_request_ack', 'options', 'configuration', 'configuration_ack', 'secret', 'secret_ack']) {
    if (msg[k] !== undefined) return k;
  }
  return null;
}

// ---------------------------------------------------------------- control (RemoteMessage)

export const encodeRemote = (obj) => encodeMessage(schema, REMOTE_MESSAGE, obj);
export const decodeRemote = (buf, opts) => decodeMessage(schema, REMOTE_MESSAGE, buf, opts);

/** Name of the (first) field set in a RemoteMessage, or null. */
export function remoteKind(msg) {
  for (const f of schema.message(REMOTE_MESSAGE).fields) if (msg[f.name] !== undefined) return f.name;
  return null;
}

/** Messages sent by the client on the remote port. */
export const clientRemote = {
  configure: (features, { packageName, appVersion, model, vendor } = {}) => ({
    remote_configure: {
      code1: features,
      device_info: {
        ...(model ? { model } : {}),
        ...(vendor ? { vendor } : {}),
        unknown1: 1,
        unknown2: '1',
        package_name: packageName,
        app_version: appVersion,
      },
    },
  }),
  setActive: (features) => ({ remote_set_active: { active: features } }),
  pingResponse: (val1) => ({ remote_ping_response: { val1 } }),
  key: (key, direction = 'SHORT') => ({ remote_key_inject: { key_code: keyCodeName(keyCodeNumber(key)), direction } }),
  imeBatchEdit: ({ imeCounter, fieldCounter, text, start = text.length, end = text.length }) => ({
    remote_ime_batch_edit: {
      ime_counter: imeCounter,
      field_counter: fieldCounter,
      edit_info: [{ insert: 1, text_field_status: { start, end, value: text } }],
    },
  }),
  appLink: (appLink) => ({ remote_app_link_launch_request: { app_link: appLink } }),
  voiceBegin: (sessionId) => ({ remote_voice_begin: { session_id: sessionId } }),
  voicePayload: (sessionId, samples) => ({ remote_voice_payload: { session_id: sessionId, samples } }),
  voiceEnd: (sessionId) => ({ remote_voice_end: { session_id: sessionId } }),
};

/** Messages sent by the TV on the remote port. */
export const tvRemote = {
  configure: (features, deviceInfo) => ({ remote_configure: { code1: features, device_info: deviceInfo } }),
  setActive: () => ({ remote_set_active: {} }),
  pingRequest: (val1, val2) => ({ remote_ping_request: { val1, val2 } }),
  start: (started) => ({ remote_start: { started } }),
  volume: ({ playerModel, level, max, muted, unknown1 = 0, unknown2 = 0, unknown4 = 0, unknown5 = 0 }) => ({
    remote_set_volume_level: {
      unknown1, unknown2, player_model: playerModel, unknown4, unknown5,
      volume_max: max, volume_level: level, volume_muted: muted,
    },
  }),
  imeKeyInject: (appInfo, textFieldStatus) => ({
    remote_ime_key_inject: { app_info: appInfo, ...(textFieldStatus ? { text_field_status: textFieldStatus } : {}) },
  }),
  imeShowRequest: (status) => ({ remote_ime_show_request: { remote_text_field_status: status } }),
  imeBatchEdit: (imeCounter, fieldCounter) => ({ remote_ime_batch_edit: { ime_counter: imeCounter, field_counter: fieldCounter } }),
  voiceBegin: (sessionId, packageName) => ({ remote_voice_begin: { session_id: sessionId, package_name: packageName } }),
  voicePayload: (sessionId) => ({ remote_voice_payload: { session_id: sessionId } }),
  error: (message) => ({ remote_error: { value: true, message } }),
};
