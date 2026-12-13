#!/usr/bin/env node
// Generator of shared/protocol-fixtures/lg/*.json (every file except README.md). Edit the data here,
// not the JSON, then run it; the output is deterministic. The self-test runs the check mode.
//
//   node tools/mock-tvs/lg/gen-fixtures.mjs            # (re)write the fixture files
//   node tools/mock-tvs/lg/gen-fixtures.mjs --check    # exit 1 if a file differs from this script
//   node tools/mock-tvs/lg/gen-fixtures.mjs --out <dir>
//
// Values are synthetic test data (a private LAN address so the TOFU rule applies, RFC 7042
// documentation MACs, fake keys and serials) in payload shapes taken from the sources listed per
// case; nothing here is copied from LG software.
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

export const DEFAULT_OUT = resolve(dirname(fileURLToPath(import.meta.url)), '../../../shared/protocol-fixtures/lg');

const SCHEMA = 'telemote.protocol-fixture/1';
const TV = '192.168.1.50';
const KEY = '00112233445566778899aabbccddeeff';
const UNKNOWN_KEY = 'ffeeddccbbaa99887766554433221100';
const UUID = 'c0ffee00-0000-4000-8000-000000000001';
const SOCK_HASH = '0123456789abcdef0123456789abcdef01234567';
const RES = 'abcdefabcdefabcdefabcdefabcdefabcdefabcd';

const S = {
  connectsdkClient: 'https://github.com/ConnectSDK/Connect-SDK-Android-Core/blob/HEAD/src/com/connectsdk/service/webos/WebOSTVServiceSocketClient.java',
  connectsdkService: 'https://github.com/ConnectSDK/Connect-SDK-Android-Core/blob/HEAD/src/com/connectsdk/service/WebOSTVService.java',
  connectsdkDevice: 'https://github.com/ConnectSDK/Connect-SDK-Android-Core/blob/HEAD/src/com/connectsdk/service/webos/WebOSTVDeviceService.java',
  connectsdkMouse: 'https://github.com/ConnectSDK/Connect-SDK-Android-Core/blob/HEAD/src/com/connectsdk/service/webos/WebOSTVMouseSocketConnection.java',
  connectsdkKeyboard: 'https://github.com/ConnectSDK/Connect-SDK-Android-Core/blob/HEAD/src/com/connectsdk/service/webos/WebOSTVKeyboardInput.java',
  aiowebostv: 'https://github.com/home-assistant-libs/aiowebostv/blob/HEAD/aiowebostv/webos_client.py',
  aiowebostvTests: 'https://github.com/home-assistant-libs/aiowebostv/blob/HEAD/tests/test_webos_client.py',
  aiowebostvEndpoints: 'https://github.com/home-assistant-libs/aiowebostv/blob/HEAD/aiowebostv/endpoints.py',
  aio112: 'https://github.com/home-assistant-libs/aiowebostv/pull/112',
  aio500: 'https://github.com/home-assistant-libs/aiowebostv/pull/500',
  aio501: 'https://github.com/home-assistant-libs/aiowebostv/pull/501',
  aio720: 'https://github.com/home-assistant-libs/aiowebostv/issues/720',
  aio737: 'https://github.com/home-assistant-libs/aiowebostv/pull/737',
  aio783: 'https://github.com/home-assistant-libs/aiowebostv/pull/783',
  aio784: 'https://github.com/home-assistant-libs/aiowebostv/pull/784',
  aio798: 'https://github.com/home-assistant-libs/aiowebostv/pull/798',
  aio805: 'https://github.com/home-assistant-libs/aiowebostv/pull/805',
  aio818: 'https://github.com/home-assistant-libs/aiowebostv/pull/818',
  aio718: 'https://github.com/home-assistant-libs/aiowebostv/issues/718',
  aio728: 'https://github.com/home-assistant-libs/aiowebostv/issues/728',
  ha131981: 'https://github.com/home-assistant/core/issues/131981',
  ha147557: 'https://github.com/home-assistant/core/issues/147557',
  ha156874: 'https://github.com/home-assistant/core/issues/156874',
  ha172703: 'https://github.com/home-assistant/core/issues/172703',
  ha172703c: 'https://github.com/home-assistant/core/issues/172703#issuecomment-5333190080',
  ha178294: 'https://github.com/home-assistant/core/issues/178294',
  ha180025: 'https://github.com/home-assistant/core/issues/180025',
  ha182486: 'https://github.com/home-assistant/core/issues/182486',
  ha183602: 'https://github.com/home-assistant/core/issues/183602',
  ha193097: 'https://github.com/home-assistant/core/issues/193097',
  lgtv2Readme: 'https://github.com/hobbyquaker/lgtv2/blob/HEAD/README.md',
  lgtv2Changelog: 'https://github.com/hobbyquaker/lgtv2/blob/HEAD/CHANGELOG.md',
  lgtv2Index: 'https://github.com/hobbyquaker/lgtv2/blob/HEAD/index.js',
  lgtv2i52: 'https://github.com/hobbyquaker/lgtv2/issues/52',
  bscpylgtv: 'https://github.com/chros73/bscpylgtv/blob/HEAD/bscpylgtv/webos_client.py',
  bscpyManifest: 'https://github.com/chros73/bscpylgtv/blob/HEAD/docs/manifests/manifest-comp.json',
  pywebostv: 'https://github.com/supersaiyanmode/PyWebOSTV/blob/HEAD/pywebostv/controls.py',
  pywebostv29: 'https://github.com/supersaiyanmode/PyWebOSTV/issues/29',
  aiopylgtv26: 'https://github.com/bendavid/aiopylgtv/issues/26',
  openhab7243: 'https://github.com/openhab/openhab-addons/issues/7243',
  openhab9000: 'https://github.com/openhab/openhab-addons/issues/9000',
  homebridge101: 'https://github.com/grzegorz914/homebridge-lgwebos-tv/issues/101',
  nodered51: 'https://github.com/hobbyquaker/node-red-contrib-lgtv/issues/51',
  lgremote71: 'https://github.com/klattimer/LGWebOSRemote/issues/71',
  lgremoteScan: 'https://github.com/klattimer/LGWebOSRemote/blob/HEAD/LGTV/scan.py',
  upnp154: 'https://github.com/StevenLooman/async_upnp_client/issues/154',
  lgtvc351: 'https://github.com/JPersson77/LGTVCompanion/issues/351',
  webosclient: 'https://github.com/jareksedy/WebOSClient',
  orishas: 'https://github.com/Orishas/webostv-webos26-fix',
  couchtv89: 'https://github.com/Seagey/couch-tv/issues/89',
  couchtv136: 'https://github.com/Seagey/couch-tv/issues/136',
  couchtvBridge: 'https://github.com/Seagey/couch-tv/blob/HEAD/bridge/lg.py',
  bscpyButtons: 'https://github.com/chros73/bscpylgtv/blob/HEAD/bscpylgtv/buttons.py',
  haWebostvSources: 'https://github.com/home-assistant/core/blob/55fac39dc04c9cff0ac4271ff7263376b6f63024/homeassistant/components/webostv/media_player.py#L200-L245',
  rfc6455: 'https://www.rfc-editor.org/rfc/rfc6455',
  rfc7042: 'https://www.rfc-editor.org/rfc/rfc7042#section-2.1.2',
};

const MANIFEST = {
  manifestVersion: 1,
  appVersion: '1.0',
  permissions: [
    'LAUNCH', 'LAUNCH_WEBAPP', 'APP_TO_APP', 'CLOSE',
    'CONTROL_AUDIO', 'CONTROL_DISPLAY', 'CONTROL_INPUT_JOYSTICK', 'CONTROL_INPUT_MEDIA_PLAYBACK',
    'CONTROL_INPUT_TEXT', 'CONTROL_INPUT_TV', 'CONTROL_MOUSE_AND_KEYBOARD', 'CONTROL_POWER',
    'CONTROL_TV_SCREEN', 'READ_APP_STATUS', 'READ_CURRENT_CHANNEL', 'READ_INPUT_DEVICE_LIST',
    'READ_INSTALLED_APPS', 'READ_NETWORK_STATE', 'READ_POWER_STATE', 'READ_RUNNING_APPS',
    'READ_SETTINGS', 'READ_TV_CHANNEL_LIST', 'WRITE_NOTIFICATION_TOAST',
  ],
};

const reg = (extra = {}, manifest = MANIFEST) => ({
  type: 'register', id: 'register_0',
  payload: { forcePairing: false, pairingType: 'PROMPT', ...extra, manifest },
});
const req = (id, uri, payload = {}) => ({ type: 'request', id, uri, payload });
const sub = (id, uri, payload = {}) => ({ type: 'subscribe', id, uri, payload });
const unsub = (id, uri) => ({ type: 'unsubscribe', id, uri });
const res = (id, payload) => ({ type: 'response', id, payload });
const err = (id, error, payload = {}) => ({ type: 'error', id, error, payload });
const C = (json, extra = {}) => ({ from: 'client', on: 'main', json, ...extra });
const T = (json, extra = {}) => ({ from: 'tv', on: 'main', json, ...extra });
const P = (text, meaning) => ({ from: 'client', on: 'pointer', text, ...(meaning ? { meaning } : {}) });
const KEY_DYNAMIC = { dynamic: ['payload.client-key'], match: { 'payload.client-key': '^[0-9a-f]{32}$' } };
const OK = { returnValue: true };

// ---------------------------------------------------------------- static TV data
const HELLO = {
  webos26: { protocolVersion: 1, deviceType: 'tv', deviceOS: 'webOS', deviceOSVersion: '4.1.0', deviceOSReleaseVersion: '11.2.0', deviceUUID: UUID, pairingTypes: ['PIN', 'PROMPT', 'COMBINED', 'LGSWITCH-PIN'] },
  webos6: { protocolVersion: 1, deviceType: 'tv', deviceOS: 'webOS', deviceOSVersion: '6.4.0', deviceOSReleaseVersion: '6.4.0', deviceUUID: UUID, pairingTypes: ['PIN', 'PROMPT', 'COMBINED'] },
  legacy: { protocolVersion: 1, deviceType: 'tv', deviceOS: 'webOS', deviceOSVersion: '4.4.3', deviceOSReleaseVersion: '4.4.3', deviceUUID: UUID, pairingTypes: ['PIN', 'PROMPT'] },
};
const SYSINFO = {
  webos26: { returnValue: true, features: { dvr: true }, receiverType: 'DVB', modelName: 'OLED65C25LB', serialNumber: '000AAAA00000', programMode: true },
  webos6: { returnValue: true, features: { dvr: true }, receiverType: 'dvb', modelName: 'OLED55C1', serialNumber: '000AAAA00000' },
  legacy: { returnValue: true, features: { '3d': false, dvr: true }, receiverType: 'dvb', modelName: 'OLED55C8PLA', serialNumber: '000AAAA00000' },
};
const icon = (n) => `http://${TV}:3000/resources/${RES}/${n}`;
const LAUNCH_POINTS = [
  { systemApp: true, removable: false, relaunch: false, largeIcon: icon('icon_antenna_130x130.png'), bgImages: [], userData: '', id: 'com.webos.app.livetv', title: 'Live TV', bgColor: '', iconColor: '#a3c125', appDescription: '', lptype: 'default', params: {}, bgImage: icon('livetv_bg.png'), unmovable: false, icon: icon('icon_antenna_80x80.png'), launchPointId: 'com.webos.app.livetv_default', favicon: '', imageForRecents: '', tileSize: 'normal' },
  { systemApp: false, removable: true, relaunch: false, largeIcon: icon('netflix_130x130.png'), bgImages: [], userData: '', id: 'netflix', title: 'Netflix', bgColor: '', iconColor: '#000000', appDescription: '', lptype: 'default', params: {}, bgImage: icon('netflix_bg.png'), unmovable: false, icon: icon('netflix_80x80.png'), launchPointId: 'netflix_default', favicon: '', imageForRecents: '', tileSize: 'normal' },
  { systemApp: false, removable: true, relaunch: false, largeIcon: icon('youtube_130x130.png'), bgImages: [], userData: '', id: 'youtube.leanback.v4', title: 'YouTube', bgColor: '', iconColor: '#ff0000', appDescription: '', lptype: 'default', params: {}, bgImage: icon('youtube_bg.png'), unmovable: false, icon: icon('youtube_80x80.png'), launchPointId: 'youtube.leanback.v4_default', favicon: '', imageForRecents: '', tileSize: 'normal' },
  { systemApp: true, removable: false, relaunch: false, largeIcon: icon('browser_130x130.png'), bgImages: [], userData: '', id: 'com.webos.app.browser', title: 'Web Browser', bgColor: '', iconColor: '#2e6dbd', appDescription: '', lptype: 'default', params: {}, bgImage: icon('browser_bg.png'), unmovable: false, icon: icon('browser_80x80.png'), launchPointId: 'com.webos.app.browser_default', favicon: '', imageForRecents: '', tileSize: 'normal' },
];
const APPS = [
  { id: 'com.webos.app.livetv', title: 'Live TV', icon: icon('icon_antenna_80x80.png'), systemApp: true, visible: true },
  { id: 'netflix', title: 'Netflix', icon: icon('netflix_80x80.png'), systemApp: false, visible: true },
  { id: 'youtube.leanback.v4', title: 'YouTube', icon: icon('youtube_80x80.png'), systemApp: false, visible: true },
  { id: 'com.webos.app.browser', title: 'Web Browser', icon: icon('browser_80x80.png'), systemApp: true, visible: true },
  { id: 'com.webos.app.hdmi1', title: 'HDMI 1', icon: icon('hdmi_80x80.png'), systemApp: true, visible: false },
];
const input = (n, label, connected, iconName) => ({ id: `HDMI_${n}`, label, port: n, connected, appId: `com.webos.app.hdmi${n}`, icon: icon(iconName), modified: label !== `HDMI ${n}`, lastUniqueId: connected ? 255 : 0, hdmiPlugIn: connected, dongleConnected: false, subList: [], subCount: 0, favorite: false });
const INPUTS = [input(1, 'PC', true, 'pc.png'), input(2, 'HDMI 2', true, 'hdmi.png'), input(3, 'HDMI 3', false, 'hdmi.png'), input(4, 'HDMI 4', false, 'hdmi.png')];
// Labels as a user could type them when renaming inputs on the TV, and an entry without a label.
const withoutLabel = ({ label, ...rest }) => rest;
const RENAMED_INPUTS = [
  input(1, 'PlayStation 5', true, 'hdmi.png'),
  input(2, 'Oturma odası – Apple TV', true, 'hdmi.png'),
  input(3, 'جهاز الألعاب', false, 'hdmi.png'),
  withoutLabel(input(4, 'HDMI 4', false, 'hdmi.png')),
];
const DUAL_NULL = { dualChannelId: null, dualChannelTypeName: null, dualChannelTypeId: null, dualChannelNumber: null };
// Exact getCurrentChannel subscription payload from openhab-addons#7243 (TV not identified).
const CURRENT_CHANNEL_CAPTURE = { subscribed: true, channelId: '1_25_15_15_2_515_8442', physicalNumber: 25, isScrambled: false, channelTypeName: 'Terrestrial Digital TV', isLocked: false, dualChannel: DUAL_NULL, isChannelChanged: false, channelModeName: 'Terrestrial', channelNumber: '15', isFineTuned: false, channelTypeId: 1, isDescrambled: false, isReplaceChannel: false, isSkipped: false, isHEVCChannel: false, hybridtvType: null, isInvisible: false, favoriteGroup: null, channelName: 'BFM TV', channelModeId: 0, signalChannelId: '2_515_8442' };
const chan = (id, num, name, phys, sig) => ({ channelId: id, channelNumber: num, channelName: name, channelModeId: 0, channelModeName: 'Terrestrial', channelTypeId: 1, channelTypeName: 'Terrestrial Digital TV', majorNumber: Number(num), minorNumber: 0, physicalNumber: phys, signalChannelId: sig, isSkipped: false, isLocked: false, isScrambled: false, isInvisible: false, favoriteGroup: null });
const CHANNELS = [
  chan('1_25_14_14_2_514_8441', '14', 'Channel Fourteen', 25, '2_514_8441'),
  chan('1_25_15_15_2_515_8442', '15', 'BFM TV', 25, '2_515_8442'),
  chan('1_31_16_16_3_516_8443', '16', 'Channel Sixteen', 31, '3_516_8443'),
];
const GETINFO = { p2pInfo: { macAddress: '00:00:5E:00:53:03' }, returnValue: true, subscribed: false, wifiInfo: { macAddress: '00:00:5E:00:53:02' }, wiredInfo: { macAddress: '00:00:5E:00:53:01' } };
const SERVICES = { returnValue: true, services: [
  { name: 'api', version: 1 }, { name: 'audio', version: 1 }, { name: 'config', version: 1 }, { name: 'media.controls', version: 1 },
  { name: 'media.viewer', version: 1 }, { name: 'pairing', version: 1 }, { name: 'settings', version: 1 }, { name: 'system', version: 1 },
  { name: 'system.launcher', version: 1 }, { name: 'system.notifications', version: 1 }, { name: 'tv', version: 1 }, { name: 'webapp', version: 2 },
] };
const VOL5 = (volume, muted = false, extra = {}) => ({ volumeStatus: { activeStatus: true, adjustVolume: true, maxVolume: 100, muteStatus: muted, volume, mode: 'normal', soundOutput: 'tv_speaker', ...extra.status }, returnValue: true, callerId: extra.callerId ?? 'secondscreen.client' });
const b64 = (s) => Buffer.from(s, 'utf8').toString('base64');

// ---------------------------------------------------------------- files
const files = {};

files['handshake.json'] = {
  area: 'handshake',
  description: 'hello, getSystemInfo before registration and every register outcome. Frames are exact; only the client-key of a freshly paired TV is dynamic (32 lowercase hex in the mock, opaque string on real TVs).',
  cases: [
    { name: 'hello.webos26', description: 'hello with the mandatory empty payload; reply of a webOS 26 generation TV (release 11.2.0). The reply has no id.', evidence: 'capture', sources: [S.ha172703, S.aio500], firmware: 'webOS 26 generation, deviceOSReleaseVersion 11.2.0 (OLED65C25LB, OLED65G56LS)', replay: { profile: 'webos26', registered: false },
      steps: [C({ id: 'hello', type: 'hello', payload: {} }), T({ type: 'hello', payload: HELLO.webos26 })] },
    { name: 'hello.webos6', description: 'webOS 6 hello reply. pairingTypes as observed on webOS 6.4; the version strings are illustrative.', evidence: 'synthetic', sources: [S.ha147557], firmware: 'webOS 6.x', replay: { profile: 'webos6', registered: false },
      steps: [C({ id: 'hello', type: 'hello', payload: {} }), T({ type: 'hello', payload: HELLO.webos6 })] },
    { name: 'hello.legacy', description: 'Mock profile "legacy" (webOS 3.5/4.x behaviours). Values are illustrative, not captured.', evidence: 'synthetic', sources: [], firmware: 'webOS 4.x', replay: { profile: 'legacy', registered: false },
      steps: [C({ id: 'hello', type: 'hello', payload: {} }), T({ type: 'hello', payload: HELLO.legacy })] },
    { name: 'hello.without-payload-ignored', description: 'Recent firmware does not answer a hello without a payload key; the client must always send "payload":{}. A harness may shorten silenceMs.', evidence: 'capture', sources: [S.ha147557, S.aio500], firmware: 'webOS 25 (fw 33.20.60); the mock applies it to the webos26 profile too', replay: { profile: 'webos26', registered: false },
      steps: [C({ id: 'hello', type: 'hello' }), { from: 'tv', on: 'main', silenceMs: 10000 }] },
    { name: 'getSystemInfo.before-register', description: 'Sent between hello and register (aiowebostv: newer webOS requires it). serialNumber is personal data (redacted here).', evidence: 'capture', sources: [S.ha172703, S.aio501], firmware: 'OLED65C25LB, release 11.2.0', replay: { profile: 'webos26', registered: false, afterHello: true },
      steps: [C(req('get_sys_info', 'ssap://system/getSystemInfo')), T(res('get_sys_info', SYSINFO.webos26))] },
    { name: 'getSystemInfo.webos2-capture', description: 'Decode-only: older reply shape (65UF950T-TA, webOS 2.0 era) with a 3d feature flag.', evidence: 'capture', sources: [S.homebridge101], firmware: 'webOS 2.0', replay: null,
      steps: [C(req('2', 'ssap://system/getSystemInfo')), T(res('2', { features: { '3d': true, dvr: true }, receiverType: 'dvb', modelName: '65UF950T-TA', returnValue: true }))] },
    { name: 'register.prompt-accepted', description: 'First pairing: PROMPT acknowledgement (a response frame, not the end of the handshake), the user accepts on the TV, registered with a new client-key.', evidence: 'reference', sources: [S.connectsdkClient, S.aiowebostv, S.lgtv2Index, S.aio720], replay: { profile: 'webos26', registered: false, afterHello: true, options: { prompt: 'accept' } },
      steps: [C(reg()), T(res('register_0', { pairingType: 'PROMPT', returnValue: true })), { from: 'user', action: 'accept-prompt' }, T({ type: 'registered', id: 'register_0', payload: { 'client-key': KEY } }, KEY_DYNAMIC)] },
    { name: 'register.prompt-declined', description: 'The user declines on the TV. Error text per lgtv2 source comment; not captured on hardware (aiowebostv fake TV uses "403 User denied access").', evidence: 'reference', sources: [S.lgtv2Index], replay: { profile: 'webos26', registered: false, afterHello: true, options: { prompt: 'deny' } },
      steps: [C(reg()), T(res('register_0', { pairingType: 'PROMPT', returnValue: true })), { from: 'user', action: 'decline-prompt' }, T(err('register_0', '403 cancelled'))] },
    { name: 'register.prompt-timeout', description: 'Nobody answers: the TV removes the prompt after 120 s and sends 403 cancelled. A harness may shorten the clock step.', evidence: 'reference', sources: [S.aio818, S.aiowebostv], firmware: 'observed on OLED65C3 (webOS 23)', replay: { profile: 'webos26', registered: false, afterHello: true, options: { prompt: 'timeout' } },
      steps: [C(reg()), T(res('register_0', { pairingType: 'PROMPT', returnValue: true })), { from: 'clock', ms: 120000 }, T(err('register_0', '403 cancelled'))] },
    { name: 'register.client-key-reuse', description: 'Stored key accepted: registered immediately, no prompt and no PROMPT acknowledgement.', evidence: 'reference', sources: [S.connectsdkClient, S.aiowebostv], replay: { profile: 'webos26', registered: false, afterHello: true, options: { clientKeys: [KEY] } },
      steps: [C(reg({ 'client-key': KEY })), T({ type: 'registered', id: 'register_0', payload: { 'client-key': KEY } })] },
    { name: 'register.registered-without-key', description: 'Some TVs answer registered without a client-key: keep the stored key.', evidence: 'reference', sources: [S.aio737], replay: { profile: 'webos26', registered: false, afterHello: true, options: { clientKeys: [KEY], registeredWithoutKey: true } },
      steps: [C(reg({ 'client-key': KEY })), T({ type: 'registered', id: 'register_0', payload: {} })] },
    { name: 'register.unknown-client-key', description: 'A key the TV does not know (TV reset, device removed on the TV) is treated like no key: prompt and a new key. Behaviour inferred, not captured.', evidence: 'synthetic', sources: [S.lgtv2Readme], replay: { profile: 'webos26', registered: false, afterHello: true, options: { prompt: 'accept' } },
      steps: [C(reg({ 'client-key': UNKNOWN_KEY })), T(res('register_0', { pairingType: 'PROMPT', returnValue: true })), { from: 'user', action: 'accept-prompt' }, T({ type: 'registered', id: 'register_0', payload: { 'client-key': KEY } }, KEY_DYNAMIC)] },
    { name: 'register.pin', description: 'PIN pairing: the TV shows a PIN, the client sends it with ssap://pairing/setPin (id register_1). Not tested on hardware by lgtv2; the id of the registered frame is not known (the mock uses register_0).', evidence: 'reference', sources: [S.bscpylgtv, S.connectsdkClient], replay: { profile: 'webos26', registered: false, afterHello: true, options: { pin: '123456' } },
      steps: [C(reg({ pairingType: 'PIN' })), T(res('register_0', { pairingType: 'PIN', returnValue: true })), { from: 'user', action: 'read-pin', pin: '123456' }, C(req('register_1', 'ssap://pairing/setPin', { pin: '123456' })), T({ type: 'registered', id: 'register_0', payload: { 'client-key': KEY } }, KEY_DYNAMIC)] },
    { name: 'register.pin-wrong', description: 'Wrong PIN. The real reply is not known: the mock answers with an error frame whose text is invented. Match on type "error", never on the text.', evidence: 'synthetic', sources: [], replay: { profile: 'webos26', registered: false, afterHello: true, options: { pin: '123456' } },
      steps: [C(reg({ pairingType: 'PIN' })), T(res('register_0', { pairingType: 'PIN', returnValue: true })), C(req('register_1', 'ssap://pairing/setPin', { pin: '000000' })), T(err('register_1', '403 invalid pin (mock)'))] },
    { name: 'register.signed-manifest-blacklisted', description: 'webOS 26 rejects any manifest with a signatures block before showing a prompt; later requests on the connection fail as not registered. The signature here is a FAKE placeholder, not LG\'s: Telemote never sends a signed manifest.', evidence: 'capture', sources: [S.ha172703, S.ha172703c, S.aio718, S.lgtv2Changelog], firmware: 'webOS 26 (fw 43.x; 11.2.0 on upgraded 2022-2025 models)', replay: { profile: 'webos26', registered: false, afterHello: true },
      steps: [
        C(reg({}, { manifestVersion: 1, appVersion: '1.0', signed: { appId: 'com.example.fake', permissions: ['TEST_SECURE'], serial: 'FAKE' }, permissions: MANIFEST.permissions, signatures: [{ signatureVersion: 1, signature: 'RkFLRS1OT1QtQS1SRUFMLVNJR05BVFVSRQ==' }] })),
        T(err('register_0', '403 Pairing rejected: blacklisted certificate detected')),
        C(req(0, 'ssap://com.webos.service.networkinput/getPointerInputSocket')),
        T(err(0, '401 insufficient permissions (not registered)')),
      ] },
    { name: 'register.booting', description: 'A paired TV that is still booting rejects the registration; transient, reconnect after a short delay.', evidence: 'reference', sources: [S.aio798], firmware: 'observed on webOS 4.1', replay: { profile: 'webos26', registered: false, afterHello: true, options: { clientKeys: [KEY], booting: 1 } },
      steps: [C(reg({ 'client-key': KEY })), T(err('register_0', '400 prevent registering your device with TV'))] },
    { name: 'request.before-register', description: 'Requests other than hello/getSystemInfo before registered fail. Exact frame from a webOS 26 log (aiowebostv uses integer ids).', evidence: 'capture', sources: [S.ha172703], firmware: 'release 11.2.0', replay: { profile: 'webos26', registered: false, afterHello: true },
      steps: [C(req(0, 'ssap://com.webos.service.networkinput/getPointerInputSocket')), T(err(0, '401 insufficient permissions (not registered)'))] },
  ],
};

files['ssap-audio.json'] = {
  area: 'ssap-audio',
  description: 'Volume, mute and sound output. Mock initial state: volume 9, not muted, tv_speaker.',
  cases: [
    { name: 'volumeUp', description: '', evidence: 'reference', sources: [S.aiowebostvEndpoints, S.lgtv2Readme], replay: { profile: 'webos26', registered: true },
      steps: [C(req('10', 'ssap://audio/volumeUp')), T(res('10', OK))] },
    { name: 'volumeDown', description: '', evidence: 'reference', sources: [S.aiowebostvEndpoints], replay: { profile: 'webos26', registered: true },
      steps: [C(req('11', 'ssap://audio/volumeDown')), T(res('11', OK))] },
    { name: 'setVolume', description: '', evidence: 'reference', sources: [S.lgtv2Readme], replay: { profile: 'webos26', registered: true },
      steps: [C(req('12', 'ssap://audio/setVolume', { volume: 12 })), T(res('12', OK))] },
    { name: 'setMute', description: '', evidence: 'reference', sources: [S.lgtv2Readme], replay: { profile: 'webos26', registered: true },
      steps: [C(req('13', 'ssap://audio/setMute', { mute: true })), T(res('13', OK))] },
    { name: 'getVolume.webos5', description: 'volumeStatus shape (webOS 5+). Captured on an LG CX.', evidence: 'capture', sources: [S.aiopylgtv26], firmware: 'webOS 5.0+', replay: { profile: 'webos26', registered: true },
      steps: [C(req('14', 'ssap://audio/getVolume')), T(res('14', VOL5(9)))] },
    { name: 'getVolume.webos3-flat', description: 'Flat shape of older firmware (49UJ6565, webOS 3.5), as a subscription reply. Mock profile legacy uses it.', evidence: 'capture', sources: [S.aiopylgtv26], firmware: 'webOS 3.5', replay: { profile: 'legacy', registered: true },
      steps: [C(sub('15', 'ssap://audio/getVolume')), T(res('15', { returnValue: true, volumeMax: 100, muted: false, scenario: 'mastervolume_tv_speaker', subscribed: true, volume: 9, action: 'requested', active: false }))] },
    { name: 'getVolume.update-cause-capture', description: 'Decode-only: subscription update after the TV remote changed the volume (cause inside volumeStatus, callerId com.webos.platformstarfish; this firmware omits mode).', evidence: 'capture', sources: [S.openhab9000], firmware: '2020 model (webOS 5)', replay: null,
      steps: [C(sub(2, 'ssap://audio/getVolume')), T(res(2, { volumeStatus: { activeStatus: true, adjustVolume: true, maxVolume: 100, muteStatus: false, volume: 11, soundOutput: 'tv_speaker', cause: 'volumeUp' }, returnValue: true, callerId: 'com.webos.platformstarfish' }))] },
    { name: 'getVolume.setVolume-push-capture', description: 'Decode-only: push after an SSAP setVolume (cause setVolume, callerId secondscreen.client, sound output lgSoundSync).', evidence: 'capture', sources: [S.ha156874], replay: null,
      steps: [T(res(5, { volumeStatus: { cause: 'setVolume', mode: 'normal', adjustVolume: true, activeStatus: true, muteStatus: false, volume: 25, soundOutput: 'lgSoundSync', maxVolume: 100 }, returnValue: true, callerId: 'secondscreen.client' }))] },
    { name: 'getStatus.legacy-capture', description: 'Decode-only: old audio/getStatus shape (note mute, not muted). The contents of "changed" were not visible in the log.', evidence: 'capture', sources: [S.homebridge101], firmware: 'webOS 2.0 (65UF950T-TA)', replay: null,
      steps: [C(sub('16', 'ssap://audio/getStatus')), T(res('16', { scenario: 'mastervolume_ext_speaker_arc', active: false, action: 'requested', volume: 0, returnValue: true, subscribed: true, mute: false, changed: ['volume'] }))] },
    { name: 'getStatus.short-capture', description: 'Decode-only: minimal old shape.', evidence: 'capture', sources: [S.nodered51], replay: null,
      steps: [T(res('17', { returnValue: true, scenario: 'mastervolume_tv_speaker', volume: 98, mute: false }))] },
    { name: 'getSoundOutput', description: '', evidence: 'reference', sources: [S.lgtv2Readme, S.aiowebostv], replay: { profile: 'webos26', registered: true },
      steps: [C(sub('18', 'ssap://com.webos.service.apiadapter/audio/getSoundOutput')), T(res('18', { returnValue: true, soundOutput: 'tv_speaker', subscribed: true }))] },
    { name: 'changeSoundOutput', description: '', evidence: 'reference', sources: [S.lgtv2Readme], replay: { profile: 'webos26', registered: true },
      steps: [C(req('19', 'ssap://com.webos.service.apiadapter/audio/changeSoundOutput', { output: 'external_arc' })), T(res('19', OK))] },
  ],
};

files['ssap-apps.json'] = {
  area: 'ssap-apps',
  description: 'App launch, close, browser, launch points and foreground app. Mock foreground app at start: com.webos.app.livetv.',
  cases: [
    { name: 'launch', description: 'Response id is the app id; sessionId is opaque (the mock returns base64("<appId>:undefined")).', evidence: 'reference', sources: [S.connectsdkService, S.lgtv2Readme], replay: { profile: 'webos26', registered: true },
      steps: [C(req('20', 'ssap://system.launcher/launch', { id: 'netflix' })), T(res('20', { returnValue: true, id: 'netflix', sessionId: b64('netflix:undefined') }), { dynamic: ['payload.sessionId'] })] },
    { name: 'launch.with-params', description: 'Deep link via params (YouTube contentTarget).', evidence: 'reference', sources: [S.lgtv2Readme], replay: { profile: 'webos26', registered: true },
      steps: [C(req('21', 'ssap://system.launcher/launch', { id: 'youtube.leanback.v4', params: { contentTarget: 'https://www.youtube.com/watch?v=aqz-KE-bpKQ' } })), T(res('21', { returnValue: true, id: 'youtube.leanback.v4', sessionId: b64('youtube.leanback.v4:undefined') }), { dynamic: ['payload.sessionId'] })] },
    { name: 'close', description: '', evidence: 'reference', sources: [S.connectsdkService, S.lgtv2Readme], replay: { profile: 'webos26', registered: true, options: { foregroundAppId: 'netflix' } },
      steps: [C(req('22', 'ssap://system.launcher/close', { id: 'netflix' })), T(res('22', OK))] },
    { name: 'open', description: 'Opens the browser. The id value is illustrative.', evidence: 'reference', sources: [S.connectsdkService], replay: { profile: 'webos26', registered: true },
      steps: [C(req('23', 'ssap://system.launcher/open', { target: 'https://example.org' })), T(res('23', { returnValue: true, id: 'com.webos.app.browser', sessionId: b64('com.webos.app.browser:undefined') }), { dynamic: ['payload.sessionId'] })] },
    { name: 'listLaunchPoints', description: 'Subscription reply. The Live TV entry follows a captured launch point; the other entries are synthetic in the same shape. Icon URLs point at the TV (port 3000).', evidence: 'synthetic', sources: [S.aiowebostv], replay: { profile: 'webos26', registered: true },
      steps: [C(sub('24', 'ssap://com.webos.applicationManager/listLaunchPoints')), T(res('24', { subscribed: true, launchPoints: LAUNCH_POINTS, caseDetail: { change: ['NEWLIST_FROM_SDP'] }, returnValue: true }))] },
    { name: 'listApps', description: 'Synthetic subset; real entries carry many more fields.', evidence: 'synthetic', sources: [S.aiowebostvEndpoints], replay: { profile: 'webos26', registered: true },
      steps: [C(req('25', 'ssap://com.webos.applicationManager/listApps')), T(res('25', { returnValue: true, apps: APPS }))] },
    { name: 'getForegroundAppInfo', description: 'Exact subscription reply.', evidence: 'capture', sources: [S.openhab7243], replay: { profile: 'webos26', registered: true },
      steps: [C(sub('26', 'ssap://com.webos.applicationManager/getForegroundAppInfo')), T(res('26', { subscribed: true, appId: 'com.webos.app.livetv', returnValue: true, windowId: '', processId: '' }))] },
    { name: 'getMediaForegroundAppInfo', description: 'Play state service (404 on webOS 6.0). Empty list while nothing plays.', evidence: 'reference', sources: [S.aiowebostvTests, S.lgtv2Readme], replay: { profile: 'webos26', registered: true },
      steps: [C(sub('27', 'ssap://com.webos.media/getForegroundAppInfo')), T(res('27', { subscribed: true, foregroundAppInfo: [], returnValue: true }))] },
  ],
};

files['ssap-tv.json'] = {
  area: 'ssap-tv',
  description: 'Channels and external inputs. Channel APIs only work while Live TV is in the foreground.',
  cases: [
    { name: 'channelUp', description: '', evidence: 'reference', sources: [S.aiowebostvEndpoints], replay: { profile: 'webos26', registered: true },
      steps: [C(req('30', 'ssap://tv/channelUp')), T(res('30', OK))] },
    { name: 'channelDown', description: '', evidence: 'reference', sources: [S.aiowebostvEndpoints], replay: { profile: 'webos26', registered: true },
      steps: [C(req('31', 'ssap://tv/channelDown')), T(res('31', OK))] },
    { name: 'openChannel.by-id', description: 'channelId is an opaque string.', evidence: 'reference', sources: [S.connectsdkService, S.lgremote71], replay: { profile: 'webos26', registered: true },
      steps: [C(req('32', 'ssap://tv/openChannel', { channelId: '1_31_16_16_3_516_8443' })), T(res('32', OK))] },
    { name: 'openChannel.by-number', description: '', evidence: 'reference', sources: [S.connectsdkService, S.lgtv2Readme], replay: { profile: 'webos26', registered: true },
      steps: [C(req('33', 'ssap://tv/openChannel', { channelNumber: '14' })), T(res('33', OK))] },
    { name: 'getChannelList', description: 'Item fields from Connect SDK\'s parser and the getCurrentChannel captures; values and the list-level fields beyond channelList are synthetic.', evidence: 'synthetic', sources: [S.connectsdkDevice, S.openhab7243], replay: { profile: 'webos26', registered: true },
      steps: [C(req('34', 'ssap://tv/getChannelList')), T(res('34', { returnValue: true, channelList: CHANNELS, channelListCount: CHANNELS.length }))] },
    { name: 'getChannelList.no-channels-closes', description: 'On a TV without tuned channels the TV closes the WebSocket instead of answering.', evidence: 'reference', sources: [S.lgtv2Readme], firmware: 'seen on webOS 6.0', replay: { profile: 'webos26', registered: true, options: { noChannels: true } },
      steps: [C(req('35', 'ssap://tv/getChannelList')), { from: 'tv', on: 'main', closes: true }] },
    { name: 'getCurrentChannel', description: 'Exact subscription reply.', evidence: 'capture', sources: [S.openhab7243, S.homebridge101, S.pywebostv29], replay: { profile: 'webos26', registered: true },
      steps: [C(sub('36', 'ssap://tv/getCurrentChannel')), T(res('36', CURRENT_CHANNEL_CAPTURE))] },
    { name: 'getCurrentChannel.not-livetv', description: 'Outside Live TV the channel APIs fail with 500. The payload details are not captured (empty here).', evidence: 'reference', sources: [S.lgtv2Readme, S.aiowebostv], replay: { profile: 'webos26', registered: true, options: { foregroundAppId: 'netflix' } },
      steps: [C(sub('37', 'ssap://tv/getCurrentChannel')), T(err('37', '500 Application error'))] },
    { name: 'getCurrentChannel.stalled-capture', description: 'Decode-only: after switching to an HDMI input without a signal and back, the subscribe reply lacks subscribed and channel data and no updates follow.', evidence: 'capture', sources: [S.openhab7243], replay: null,
      steps: [C(sub(16, 'ssap://tv/getCurrentChannel')), T(res(16, { returnValue: true }))] },
    { name: 'getExternalInputList', description: 'HDMI_1 follows a captured entry (renamed "PC"); the others are synthetic in the same shape.', evidence: 'synthetic', sources: [S.aiowebostv], replay: { profile: 'webos26', registered: true },
      steps: [C(sub('38', 'ssap://tv/getExternalInputList')), T(res('38', { returnValue: true, devices: INPUTS, subscribed: true }))] },
    { name: 'getExternalInputList.renamed', description: 'Decode-only: label is the name the user sees and may change on the TV, in any script; an entry without a label is named by its id. Synthetic: no capture with non-Latin labels was found.', evidence: 'synthetic', sources: [S.aiowebostv, S.haWebostvSources], replay: null,
      steps: [C(sub(41, 'ssap://tv/getExternalInputList')), T(res(41, { returnValue: true, devices: RENAMED_INPUTS, subscribed: true }))] },
    { name: 'switchInput', description: '', evidence: 'reference', sources: [S.lgtv2Readme], replay: { profile: 'webos26', registered: true },
      steps: [C(req('39', 'ssap://tv/switchInput', { inputId: 'HDMI_2' })), T(res('39', OK))] },
    { name: 'switchInput.unknown-input', description: 'No capture of a refused switchInput was found: the documented 500 shape (docs/protocols/lg.md section 4) with the mock\'s text. The adapter reports it as TVError.protocolViolation, like any other 500.', evidence: 'synthetic', sources: [S.aiowebostv], replay: { profile: 'webos26', registered: true },
      steps: [C(req('40', 'ssap://tv/switchInput', { inputId: 'HDMI_9' })), T(err('40', '500 Application error', { returnValue: false, errorCode: -1000, errorText: 'unknown inputId (mock)' }))] },
  ],
};

files['ssap-power.json'] = {
  area: 'ssap-power',
  description: 'Power off, power state, screen off/on (webOS 5+ tvpower and the webOS 4.x tv.power fallback). Power on is Wake-on-LAN (wol.json).',
  cases: [
    { name: 'turnOff', description: 'The reply may never arrive; the TV then drops the connection. A harness must accept a close instead of the response.', evidence: 'reference', sources: [S.aiowebostv, S.lgtv2Readme], replay: { profile: 'webos26', registered: true },
      steps: [C(req('40', 'ssap://system/turnOff')), T(res('40', OK), { optional: true }), { from: 'tv', on: 'main', closes: true }] },
    { name: 'turnOn.missing', description: 'There is no SSAP power-on.', evidence: 'reference', sources: [S.aio805], replay: { profile: 'webos26', registered: true },
      steps: [C(req('41', 'ssap://system/turnOn')), T(err('41', '404 no such service or method'))] },
    { name: 'getPowerState', description: '', evidence: 'reference', sources: [S.aiowebostvTests, S.lgtv2Readme], replay: { profile: 'webos26', registered: true },
      steps: [C(req('42', 'ssap://com.webos.service.tvpower/power/getPowerState')), T(res('42', { returnValue: true, state: 'Active' }))] },
    { name: 'turnOffScreen', description: 'webOS 5+.', evidence: 'reference', sources: [S.aiowebostv, S.lgtv2Readme], replay: { profile: 'webos26', registered: true },
      steps: [C(req('43', 'ssap://com.webos.service.tvpower/power/turnOffScreen')), T(res('43', OK))] },
    { name: 'turnOnScreen', description: 'webOS 5+, screen currently off.', evidence: 'reference', sources: [S.aiowebostv], replay: { profile: 'webos26', registered: true, options: { power: 'Screen Off' } },
      steps: [C(req('44', 'ssap://com.webos.service.tvpower/power/turnOnScreen')), T(res('44', OK))] },
    { name: 'turnOnScreen.already-on', description: 'Exact error frame (ids were removed in the log).', evidence: 'capture', sources: [S.ha183602], firmware: 'OLED55C8PLA, webOS 4.4.3', replay: { profile: 'webos26', registered: true },
      steps: [C(req('45', 'ssap://com.webos.service.tvpower/power/turnOnScreen')), T(err('45', '500 Application error', { returnValue: false, state: 'Active', errorCode: '-102', errorText: "The current state must be 'Screen Off'" }))] },
    { name: 'turnOffScreen.legacy-404', description: 'webOS 4.x has no tvpower turnOffScreen.', evidence: 'capture', sources: [S.ha183602], firmware: 'OLED55C8PLA, webOS 4.4.3', replay: { profile: 'legacy', registered: true },
      steps: [C(req('46', 'ssap://com.webos.service.tvpower/power/turnOffScreen', { standbyMode: 'active' })), T(err('46', '404 no such service or method'))] },
    { name: 'tv.power.turnOffScreen', description: 'webOS 4.x fallback.', evidence: 'capture', sources: [S.ha183602, S.aio784], firmware: 'OLED55C8PLA, webOS 4.4.3', replay: { profile: 'legacy', registered: true },
      steps: [C(req('47', 'ssap://com.webos.service.tv.power/turnOffScreen', { standbyMode: 'active' })), T(res('47', OK))] },
    { name: 'tv.power.missing-standbyMode', description: '', evidence: 'capture', sources: [S.ha183602], firmware: 'OLED55C8PLA, webOS 4.4.3', replay: { profile: 'legacy', registered: true },
      steps: [C(req('48', 'ssap://com.webos.service.tv.power/turnOnScreen')), T(err('48', '500 Application error', { returnValue: false, errorText: 'Invalid standbyMode !!', errorCode: 'POWER_ERROR_0003' }))] },
    { name: 'tv.power.turnOnScreen-first-call', description: 'The first turnOnScreen after a turnOffScreen reports an error but turns the screen on; the next call succeeds.', evidence: 'capture', sources: [S.ha183602], firmware: 'OLED55C8PLA, webOS 4.4.3', replay: { profile: 'legacy', registered: true },
      steps: [
        C(req('49', 'ssap://com.webos.service.tv.power/turnOffScreen', { standbyMode: 'active' })), T(res('49', OK)),
        C(req('50', 'ssap://com.webos.service.tv.power/turnOnScreen', { standbyMode: 'active' })), T(err('50', '500 Application error', { returnValue: false, errorText: 'UnKnown Error', errorCode: 'POWER_ERROR_0005' })),
        C(req('51', 'ssap://com.webos.service.tv.power/turnOnScreen', { standbyMode: 'active' })), T(res('51', OK)),
      ] },
  ],
};

files['ssap-ime.json'] = {
  area: 'ssap-ime',
  description: 'Remote keyboard (text input). Send one request at a time; coalesce characters and deletes (Connect SDK).',
  cases: [
    { name: 'registerRemoteKeyboard', description: 'Subscription; the first reply shape is not captured (synthetic). Updates carry currentWidget (fields from Connect SDK\'s parser). The mock pushes a focus update after the user focuses a text field.', evidence: 'synthetic', sources: [S.connectsdkKeyboard], replay: { profile: 'webos26', registered: true },
      steps: [
        C(sub('60', 'ssap://com.webos.service.ime/registerRemoteKeyboard')), T(res('60', { returnValue: true, subscribed: true })),
        { from: 'user', action: 'focus-text-field' },
        T(res('60', { currentWidget: { focus: true, contentType: 'text', predictionEnabled: false, correctionEnabled: false, autoCapitalization: false, hiddenText: false }, focusChanged: true, returnValue: true })),
      ] },
    { name: 'insertText', description: 'replace 0 appends at the cursor.', evidence: 'reference', sources: [S.connectsdkKeyboard, S.pywebostv, S.lgtv2Readme], replay: { profile: 'webos26', registered: true },
      steps: [C(req('61', 'ssap://com.webos.service.ime/insertText', { text: 'abc', replace: 0 })), T(res('61', OK))] },
    { name: 'insertText.unicode', description: 'Non-ASCII text (Turkish letters, Arabic) is plain JSON string data.', evidence: 'synthetic', sources: [], replay: { profile: 'webos26', registered: true },
      steps: [C(req('62', 'ssap://com.webos.service.ime/insertText', { text: 'İstanbul çğıöşü مرحبا', replace: 0 })), T(res('62', OK))] },
    { name: 'deleteCharacters', description: '', evidence: 'reference', sources: [S.connectsdkKeyboard, S.pywebostv], replay: { profile: 'webos26', registered: true },
      steps: [C(req('63', 'ssap://com.webos.service.ime/deleteCharacters', { count: 3 })), T(res('63', OK))] },
    { name: 'sendEnterKey', description: '', evidence: 'reference', sources: [S.connectsdkKeyboard, S.pywebostv], replay: { profile: 'webos26', registered: true },
      steps: [C(req('64', 'ssap://com.webos.service.ime/sendEnterKey')), T(res('64', OK))] },
  ],
};

files['ssap-system.json'] = {
  area: 'ssap-system',
  description: 'System information, services, network info (MACs), media keys, toasts and the calls an unsigned registration cannot use.',
  cases: [
    { name: 'getServiceList', description: 'aiowebostv reads "services"; the item shape and the list are synthetic.', evidence: 'synthetic', sources: [S.aiowebostv], replay: { profile: 'webos26', registered: true },
      steps: [C(req('70', 'ssap://api/getServiceList')), T(res('70', SERVICES))] },
    { name: 'getinfo', description: 'Network interfaces with MAC addresses (uppercase). Works unsigned. MACs here are RFC 7042 documentation values.', evidence: 'capture', sources: [S.ha193097, S.ha182486, S.rfc7042], replay: { profile: 'webos26', registered: true },
      steps: [C(req('71', 'ssap://com.webos.service.connectionmanager/getinfo')), T(res('71', GETINFO))] },
    { name: 'getinfo.webos2-missing', description: 'webOS 2.0 has no connectionmanager/getinfo (and no Wake-on-LAN).', evidence: 'capture', sources: [S.ha178294], firmware: 'webOS 2.0', replay: null,
      steps: [C(req('72', 'ssap://com.webos.service.connectionmanager/getinfo')), T(err('72', '404 no such service or method'))] },
    ...['play', 'pause', 'stop', 'rewind', 'fastForward'].map((m, i) => ({ name: `media.controls.${m}`, description: '', evidence: 'reference', sources: [S.aiowebostvEndpoints, S.lgtv2Readme], replay: { profile: 'webos26', registered: true },
      steps: [C(req(String(73 + i), `ssap://media.controls/${m}`)), T(res(String(73 + i), OK))] })),
    { name: 'createToast', description: 'toastId per WebOSClient\'s response model; value is opaque.', evidence: 'reference', sources: [S.lgtv2Readme, S.webosclient], replay: { profile: 'webos26', registered: true },
      steps: [C(req('78', 'ssap://system.notifications/createToast', { message: 'Hello from Telemote tests' })), T(res('78', { returnValue: true, toastId: 'com.webos.service.apiadapter-1700000000000' }), { dynamic: ['payload.toastId'] })] },
    { name: 'getCurrentSWInformation.unsigned', description: 'READ_UPDATE_INFO is only granted to signed manifests: use hello deviceOSReleaseVersion instead.', evidence: 'capture', sources: [S.ha193097, S.ha182486], replay: { profile: 'webos26', registered: true },
      steps: [C(req('79', 'ssap://com.webos.service.update/getCurrentSWInformation')), T(err('79', '401 insufficient permissions'))] },
    { name: 'getCurrentSWInformation.signed-capture', description: 'Decode-only, for reference: the reply a signed registration gets on webOS 2.0 (device_id is a MAC address: personal data).', evidence: 'capture', sources: [S.homebridge101], firmware: 'webOS 2.0 (65UF950T-TA)', replay: null,
      steps: [T(res('80', { returnValue: true, product_name: 'webOSTV 2.0', model_name: 'HE_DTV_W15H_AFADABAA', sw_type: 'FIRMWARE', major_ver: '04', minor_ver: '06.00', country: 'AU', device_id: '00:00:5e:00:53:01', auth_flag: 'N', ignore_disable: 'N', eco_info: '01', config_key: '00', language_code: 'en-AU' }))] },
    { name: 'setSystemSettings.unsigned', description: 'WRITE_SETTINGS is only granted to signed manifests (picture/sound settings are out of reach).', evidence: 'capture', sources: [S.ha180025, S.ha193097, S.aio728], replay: { profile: 'webos26', registered: true },
      steps: [C(req('81', 'ssap://settings/setSystemSettings', { category: 'picture', settings: { backlight: 50 } })), T(err('81', '401 insufficient permissions'))] },
    { name: 'getCurrentSWInformation.service-not-running-capture', description: 'Decode-only: a 500 with service details in the payload.', evidence: 'capture', sources: [S.ha172703], replay: null,
      steps: [T(err(2, '500 Application error', { serviceName: 'com.webos.service.update', returnValue: false, errorCode: -1, errorText: 'com.webos.service.update is not running.' }))] },
  ],
};

const volPush = (id, volume, cause, callerId) => T(res(id, { volumeStatus: { activeStatus: true, adjustVolume: true, maxVolume: 100, muteStatus: false, volume, mode: 'normal', soundOutput: 'tv_speaker', cause }, returnValue: true, callerId }));
files['subscriptions.json'] = {
  area: 'subscriptions',
  description: 'Subscribe, initial value, pushed updates (same id), unsubscribe. The "user" steps are changes made on the TV itself; the mock simulates them.',
  cases: [
    { name: 'volume.updates', description: 'Initial value, a change on the TV remote (callerId com.webos.platformstarfish), a change by this client (callerId secondscreen.client), then unsubscribe (no more pushes). Payload shapes from captures; the subscribed flag on the first reply is assumed as for other subscriptions.', evidence: 'capture', sources: [S.aiopylgtv26, S.openhab9000, S.ha156874], replay: { profile: 'webos26', registered: true },
      steps: [
        C(sub('90', 'ssap://audio/getVolume')),
        T(res('90', { ...VOL5(9), subscribed: true })),
        { from: 'user', action: 'tv-remote', button: 'VOLUMEUP' },
        volPush('90', 10, 'volumeUp', 'com.webos.platformstarfish'),
        C(req('91', 'ssap://audio/setVolume', { volume: 25 })),
        T(res('91', OK), { unordered: true }),
        volPush('90', 25, 'setVolume', 'secondscreen.client'),
        C(unsub('90', 'ssap://audio/getVolume')),
        { from: 'user', action: 'tv-remote', button: 'VOLUMEDOWN' },
        { from: 'tv', on: 'main', silenceMs: 300 },
      ] },
    { name: 'foreground-app.after-launch', description: 'Launching an app pushes the new foreground app.', evidence: 'synthetic', sources: [S.openhab7243], replay: { profile: 'webos26', registered: true },
      steps: [
        C(sub('92', 'ssap://com.webos.applicationManager/getForegroundAppInfo')),
        T(res('92', { subscribed: true, appId: 'com.webos.app.livetv', returnValue: true, windowId: '', processId: '' })),
        C(req('93', 'ssap://system.launcher/launch', { id: 'netflix' })),
        T(res('93', { returnValue: true, id: 'netflix', sessionId: b64('netflix:undefined') }), { dynamic: ['payload.sessionId'], unordered: true }),
        T(res('92', { subscribed: true, appId: 'netflix', returnValue: true, windowId: '', processId: '' })),
      ] },
    { name: 'foreground-app.after-switchInput', description: 'An input on screen is the foreground app: switching to HDMI_2 pushes com.webos.app.hdmi2, the appId getExternalInputList gives HDMI_2. The current input is the input whose appId is the foreground app, as Home Assistant picks its current source.', evidence: 'reference', sources: [S.haWebostvSources, S.couchtv89], replay: { profile: 'webos26', registered: true },
      steps: [
        C(sub('96', 'ssap://com.webos.applicationManager/getForegroundAppInfo')),
        T(res('96', { subscribed: true, appId: 'com.webos.app.livetv', returnValue: true, windowId: '', processId: '' })),
        C(req('97', 'ssap://tv/switchInput', { inputId: 'HDMI_2' })),
        T(res('97', OK), { unordered: true }),
        T(res('96', { subscribed: true, appId: 'com.webos.app.hdmi2', returnValue: true, windowId: '', processId: '' })),
      ] },
    { name: 'power-state.turn-off', description: 'turnOff with a power state subscription: processing announces the shutdown while state is still Active, then the TV drops the connection. aiowebostv treats "Request Power Off" as off.', evidence: 'reference', sources: [S.aiowebostv, S.aiowebostvTests, S.lgtv2Readme], replay: { profile: 'webos26', registered: true },
      steps: [
        C(sub('94', 'ssap://com.webos.service.tvpower/power/getPowerState')),
        T(res('94', { returnValue: true, state: 'Active', subscribed: true })),
        C(req('95', 'ssap://system/turnOff')),
        T(res('95', OK), { optional: true, unordered: true }),
        T(res('94', { returnValue: true, state: 'Active', processing: 'Request Power Off', subscribed: true })),
        { from: 'tv', on: 'main', closes: true },
      ] },
    { name: 'power-state.quick-start', description: 'With Quick Start+ the TV goes to Active Standby and stays reachable (mock option quickStart). Exact processing sequence not captured.', evidence: 'synthetic', sources: [S.aiowebostvTests], replay: { profile: 'webos26', registered: true, options: { quickStart: true } },
      steps: [
        C(sub('96', 'ssap://com.webos.service.tvpower/power/getPowerState')),
        T(res('96', { returnValue: true, state: 'Active', subscribed: true })),
        C(req('97', 'ssap://system/turnOff')),
        T(res('97', OK), { unordered: true }),
        T(res('96', { returnValue: true, state: 'Active', processing: 'Prepare Active Standby', subscribed: true })),
        T(res('96', { returnValue: true, state: 'Active Standby', subscribed: true })),
      ] },
    { name: 'power-state.screen-off-on', description: 'tvpower screen off/on pushes Screen Off and Active.', evidence: 'reference', sources: [S.aiowebostv, S.lgtv2Readme], replay: { profile: 'webos26', registered: true },
      steps: [
        C(sub('98', 'ssap://com.webos.service.tvpower/power/getPowerState')),
        T(res('98', { returnValue: true, state: 'Active', subscribed: true })),
        C(req('99', 'ssap://com.webos.service.tvpower/power/turnOffScreen')),
        T(res('99', OK), { unordered: true }),
        T(res('98', { returnValue: true, state: 'Screen Off', subscribed: true })),
        C(req('100', 'ssap://com.webos.service.tvpower/power/turnOnScreen')),
        T(res('100', OK), { unordered: true }),
        T(res('98', { returnValue: true, state: 'Active', subscribed: true })),
      ] },
    { name: 'power-state.processing-capture', description: 'Decode-only: processing and reason values to recognise (aiowebostv tests). Off when state is Power Off / Suspend / Active Standby or processing contains power off / active standby / suspend.', evidence: 'reference', sources: [S.aiowebostvTests, S.aiowebostv], replay: null,
      steps: [
        T(res('94', { returnValue: true, state: 'Active', processing: 'Request Power Off Logo' })),
        T(res('94', { returnValue: true, state: 'Active', processing: 'Request Active Standby' })),
        T(res('94', { returnValue: true, state: 'Active', processing: 'Request Suspend' })),
        T(res('94', { returnValue: true, state: 'Active', processing: 'Prepare Suspend' })),
        T(res('94', { returnValue: true, state: 'Active', processing: 'Request Screen Saver' })),
        T(res('94', { returnValue: true, state: 'Screen Saver' })),
        T(res('94', { returnValue: true, state: 'Active', processing: 'Screen On' })),
        T(res('94', { returnValue: true, state: 'Suspend' })),
        T(res('94', { returnValue: true, state: 'Active', processing: 'Prepare Power On', reason: 'wakeOnLan' })),
      ] },
    { name: 'launch-points.delta', description: 'After the initial list, updates are single launch points with change and id (aiowebostv deletes on "removed"). Mock simulates an uninstall; the exact delta frame is not captured.', evidence: 'synthetic', sources: [S.aiowebostv], replay: { profile: 'webos26', registered: true },
      steps: [
        C(sub('101', 'ssap://com.webos.applicationManager/listLaunchPoints')),
        T(res('101', { subscribed: true, launchPoints: LAUNCH_POINTS, caseDetail: { change: ['NEWLIST_FROM_SDP'] }, returnValue: true })),
        { from: 'user', action: 'uninstall-app', appId: 'youtube.leanback.v4' },
        T(res('101', { ...LAUNCH_POINTS[2], change: 'removed', subscribed: true, returnValue: true })),
      ] },
  ],
};

const BUTTONS_AIOWEBOSTV = ['LEFT', 'RIGHT', 'UP', 'DOWN', 'RED', 'GREEN', 'YELLOW', 'BLUE', 'CHANNELUP', 'CHANNELDOWN', 'VOLUMEUP', 'VOLUMEDOWN', 'PLAY', 'PAUSE', 'STOP', 'REWIND', 'FASTFORWARD', 'ASTERISK', 'BACK', 'EXIT', 'ENTER', 'AMAZON', 'NETFLIX', '3D_MODE', 'AD', 'ASPECT_RATIO', 'CC', 'DASH', 'GUIDE', 'HOME', 'INFO', 'INPUT_HUB', 'LIST', 'LIVE_ZOOM', 'MAGNIFIER_ZOOM', 'MENU', 'MUTE', 'MYAPPS', 'POWER', 'PROGRAM', 'QMENU', 'RECENT', 'RECORD', 'SAP', 'SCREEN_REMOTE', 'TELETEXT', 'TEXTOPTION', '0', '1', '2', '3', '4', '5', '6', '7', '8', '9'];
const BUTTONS_BSCPYLGTV_EXTRA = ['ADVANCE_SETTING', 'ALEXA', 'EMANUAL', 'EZPIC', 'EZ_ADJUST', 'EYE_Q', 'HCEC', 'IN_START', 'IVI', 'RECLIST', 'SEARCH', 'SOCCER', 'TIMER', 'TV', 'TWIN', 'UPDOWN', 'USP', 'YANDEX'];
const btn = (name) => P(`type:button\nname:${name}\n\n`, { type: 'button', name });
files['pointer.json'] = {
  area: 'pointer',
  description: 'getPointerInputSocket and the pointer socket text protocol. Each pointer message is one WebSocket text frame of key:value lines ending with an empty line. The TV never sends anything on the pointer socket.',
  buttonNames: BUTTONS_AIOWEBOSTV,
  buttonNamesExtra: BUTTONS_BSCPYLGTV_EXTRA,
  cases: [
    { name: 'getPointerInputSocket.wss', description: 'socketPath is per session (40 hex characters); over wss it points at port 3001.', evidence: 'capture', sources: [S.ha147557], firmware: 'webOS 25', replay: { profile: 'webos26', registered: true },
      steps: [C(req('110', 'ssap://com.webos.service.networkinput/getPointerInputSocket')), T(res('110', { returnValue: true, socketPath: `wss://${TV}:3001/resources/${SOCK_HASH}/netinput.pointer.sock` }), { dynamic: ['payload.socketPath'], match: { 'payload.socketPath': '^wss://192\\.168\\.1\\.50:3001/resources/[0-9a-f]{40}/netinput\\.pointer\\.sock$' } })] },
    { name: 'getPointerInputSocket.ws', description: 'Over ws the path points at port 3000.', evidence: 'capture', sources: [S.ha131981], firmware: 'webOS 6', replay: { profile: 'webos6', transport: 'ws', registered: true },
      steps: [C(req('111', 'ssap://com.webos.service.networkinput/getPointerInputSocket')), T(res('111', { returnValue: true, socketPath: `ws://${TV}:3000/resources/${SOCK_HASH}/netinput.pointer.sock` }), { dynamic: ['payload.socketPath'], match: { 'payload.socketPath': '^ws://192\\.168\\.1\\.50:3000/resources/[0-9a-f]{40}/netinput\\.pointer\\.sock$' } })] },
    { name: 'getPointerInputSocket.missing-permission', description: 'Unsigned registration without CONTROL_MOUSE_AND_KEYBOARD: 401.', evidence: 'reference', sources: [S.lgtv2Changelog, S.lgtv2i52, S.lgtvc351], firmware: 'webOS 26', replay: { profile: 'webos26', registered: true, manifest: { manifestVersion: 1, appVersion: '1.0', permissions: MANIFEST.permissions.filter((p) => p !== 'CONTROL_MOUSE_AND_KEYBOARD' && p !== 'CONTROL_INPUT_TEXT') } },
      steps: [C(req('112', 'ssap://com.webos.service.networkinput/getPointerInputSocket')), T(err('112', '401 insufficient permissions'))] },
    { name: 'session.buttons', description: 'D-pad, OK, back, home, a digit and a colour key.', evidence: 'reference', sources: [S.connectsdkMouse, S.aiowebostv, S.lgtv2Readme], replay: { profile: 'webos26', registered: true, pointer: true },
      steps: ['UP', 'DOWN', 'LEFT', 'RIGHT', 'ENTER', 'BACK', 'HOME', '5', 'RED'].map(btn) },
    { name: 'session.pointer', description: 'Relative move, drag (down:1), click, scroll. Integers as aiowebostv sends them.', evidence: 'reference', sources: [S.connectsdkMouse, S.aiowebostv, S.pywebostv], replay: { profile: 'webos26', registered: true, pointer: true },
      steps: [
        P('type:move\ndx:10\ndy:-5\ndown:0\n\n', { type: 'move', dx: 10, dy: -5, down: 0 }),
        P('type:move\ndx:3\ndy:4\ndown:1\n\n', { type: 'move', dx: 3, dy: 4, down: 1 }),
        P('type:click\n\n', { type: 'click' }),
        P('type:scroll\ndx:0\ndy:3\n\n', { type: 'scroll', dx: 0, dy: 3 }),
      ] },
    { name: 'session.fractional-move', description: 'Connect SDK formats doubles; accepted by older firmware, unverified on webOS 26.', evidence: 'reference', sources: [S.connectsdkMouse], replay: { profile: 'webos26', registered: true, pointer: true },
      steps: [P('type:move\ndx:1.5\ndy:-0.25\ndown:0\n\n', { type: 'move', dx: 1.5, dy: -0.25, down: 0 })] },
    { name: 'session.input-hub', description: 'INPUT_HUB opens the TV\'s own input picker (Home Dashboard, later Home Hub): seen opening LG\'s input list on two 2025 TVs (release 10.3.2) and working on an OLED C5 (release 11.2.0). The adapter offers it from release major 10 (docs/protocols/lg.md section 9.3).', evidence: 'reference', sources: [S.couchtv89, S.couchtv136, S.couchtvBridge, S.bscpyButtons], firmware: 'release 10.3.2 and 11.2.0', replay: { profile: 'webos26', registered: true, pointer: true },
      steps: [btn('INPUT_HUB')] },
    { name: 'session.volume-buttons', description: 'Volume and mute over the pointer socket change the TV state like the physical remote (the mock pushes volume updates).', evidence: 'reference', sources: [S.aiowebostv], replay: { profile: 'webos26', registered: true, pointer: true },
      steps: [btn('VOLUMEUP'), btn('VOLUMEDOWN'), btn('MUTE')] },
    { name: 'malformed', description: 'Messages a correct client never sends. Real TV behaviour is unknown; the mock ignores them and records a "malformed" event. Use to test the encoder (must never produce these) and the mock.', evidence: 'synthetic', sources: [], replay: { profile: 'webos26', registered: true, pointer: true, expectMalformed: true },
      steps: [
        P('type:button\nname:HOME\n', { error: 'missing terminating empty line' }),
        P('type:button\n\n', { error: 'button without name' }),
        P('type:teleport\nx:1\n\n', { error: 'unknown type' }),
        P('type:move\ndx:ten\ndy:0\ndown:0\n\n', { error: 'non-numeric dx' }),
        P('type:button\r\nname:HOME\r\n\r\n', { error: 'CRLF line endings' }),
        P('name:HOME\ntype:button\nname:BACK\n\n', { error: 'duplicate key' }),
        P('', { error: 'empty frame' }),
        P(`type:button\nname:${'A'.repeat(300)}\n\n`, { error: 'over-long button name' }),
      ] },
  ],
};

files['errors.json'] = {
  area: 'errors',
  description: 'Every error frame observed, keyed by meaning. error is "<code> <text>"; payload may carry service details. Ids in the source logs vary in type (number or string).',
  cases: [
    { name: '400.prevent-registering', description: 'TV booting; transient.', evidence: 'reference', sources: [S.aio798], replay: null, steps: [T(err('register_0', '400 prevent registering your device with TV'))] },
    { name: '401.insufficient-permissions', description: '', evidence: 'capture', sources: [S.ha193097, S.lgtv2Changelog], replay: null, steps: [T(err('79', '401 insufficient permissions'))] },
    { name: '401.not-registered', description: '', evidence: 'capture', sources: [S.ha172703], replay: null, steps: [T(err(0, '401 insufficient permissions (not registered)'))] },
    { name: '403.cancelled', description: 'Prompt declined or timed out.', evidence: 'reference', sources: [S.lgtv2Index, S.aio818], replay: null, steps: [T(err('register_0', '403 cancelled'))] },
    { name: '403.blacklisted', description: 'Signed manifest on webOS 26.', evidence: 'capture', sources: [S.ha172703, S.aio718], replay: null, steps: [T(err('register_0', '403 Pairing rejected: blacklisted certificate detected'))] },
    { name: '404.no-such-service', description: '', evidence: 'capture', sources: [S.ha183602, S.aio805], replay: null, steps: [T(err('46', '404 no such service or method'))] },
    { name: '500.application-error.details', description: '', evidence: 'capture', sources: [S.ha183602], replay: null, steps: [T(err('45', '500 Application error', { returnValue: false, state: 'Active', errorCode: '-102', errorText: "The current state must be 'Screen Off'" }))] },
    { name: '500.application-error.numeric-code', description: 'errorCode can be a number.', evidence: 'capture', sources: [S.ha172703], replay: null, steps: [T(err(2, '500 Application error', { serviceName: 'com.webos.service.update', returnValue: false, errorCode: -1, errorText: 'com.webos.service.update is not running.' }))] },
    { name: 'response.returnValue-false', description: 'Failure inside a response frame: lgtv2 and Connect SDK treat it as an error. Not captured (synthetic).', evidence: 'synthetic', sources: [S.lgtv2Changelog], replay: null, steps: [T(res('9', { returnValue: false, errorCode: -1, errorText: 'example failure' }))] },
    { name: 'error.without-id', description: 'Defensive: an error frame without id must not crash the client (drop it or fail the oldest pending request; never match it to a random request). Not captured.', evidence: 'synthetic', sources: [], replay: null, steps: [T({ type: 'error', error: '500 Application error', payload: {} })] },
  ],
};

const mac = '00005E005301';
const magic = 'ff'.repeat(6) + mac.toLowerCase().repeat(16);
files['wol.json'] = {
  area: 'wol',
  description: 'Wake-on-LAN magic packets (UDP, no reply). webOS 3.0+ with "Mobile TV On" / "Turn on via Wi-Fi" enabled. Send to every known MAC (wired and Wi-Fi), 3 rounds 100 ms apart, to 255.255.255.255:9 and the directed broadcast.',
  cases: [
    { name: 'magic-packet.wired', description: '6 x FF + 16 x MAC = 102 bytes.', evidence: 'reference', sources: [S.lgtv2Readme, S.aio805], replay: { profile: 'webos26', registered: false, wol: true },
      steps: [{ from: 'client', on: 'udp', port: 9, address: '255.255.255.255', mac: '00:00:5E:00:53:01', hex: magic }] },
    { name: 'magic-packet.wifi', description: '', evidence: 'reference', sources: [S.lgtv2Readme], replay: { profile: 'webos26', registered: false, wol: true },
      steps: [{ from: 'client', on: 'udp', port: 9, address: '255.255.255.255', mac: '00:00:5E:00:53:02', hex: 'ff'.repeat(6) + '00005e005302'.repeat(16) }] },
    { name: 'magic-packet.wrong-mac', description: 'A packet for another MAC must not wake the mock TV.', evidence: 'synthetic', sources: [], replay: { profile: 'webos26', registered: false, wol: true, expectNoWake: true },
      steps: [{ from: 'client', on: 'udp', port: 9, address: '255.255.255.255', mac: '00:00:5E:00:53:99', hex: 'ff'.repeat(6) + '00005e005399'.repeat(16) }] },
  ],
};

const SSDP_REQ = 'M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: "ssdp:discover"\r\nMX: 2\r\nST: urn:lge-com:service:webos-second-screen:1\r\n\r\n';
files['ssdp.json'] = {
  area: 'ssdp',
  description: 'Discovery. The mock does not answer SSDP (no multicast in CI); these are parser fixtures. Address and uuid redacted.',
  cases: [
    { name: 'msearch.second-screen', description: 'The search Telemote sends (multicast, or unicast to <ip>:1900 without the multicast entitlement).', evidence: 'reference', sources: [S.connectsdkService, S.lgremoteScan], replay: null,
      steps: [{ from: 'client', on: 'ssdp', text: SSDP_REQ }] },
    { name: 'response.second-screen', description: 'Exact header set of a webOS 4.1 reply.', evidence: 'capture', sources: [S.upnp154], firmware: 'webOS 4.1.0', replay: null,
      steps: [{ from: 'tv', on: 'ssdp', text: `HTTP/1.1 200 OK\r\nLocation: http://${TV}:1048/\r\nCache-Control: max-age=1800\r\nServer: WebOS/4.1.0 UPnP/1.0\r\nEXT: \r\nUSN: uuid:00000000-0000-4000-8000-0000000000aa::urn:lge-com:service:webos-second-screen:1\r\nST: urn:lge-com:service:webos-second-screen:1\r\nDate: Tue, 24 Jan 2023 20:26:58 GMT\r\n\r\n` }] },
    { name: 'response.dlna-renderer', description: 'The same TV as a DLNA MediaRenderer: different uuid, URL-encoded TV name in DLNADeviceName.lge.com.', evidence: 'capture', sources: [S.upnp154, S.lgremoteScan], firmware: 'webOS 4.x (SM8200PLA)', replay: null,
      steps: [{ from: 'tv', on: 'ssdp', text: `HTTP/1.1 200 OK\r\nLocation: http://${TV}:1792/\r\nCache-Control: max-age=1800\r\nServer: Linux/i686 UPnP/1,0 DLNADOC/1.50 LGE WebOS TV/Version 0.9\r\nEXT: \r\nUSN: uuid:00000000-0000-4000-8000-0000000000bb::urn:schemas-upnp-org:device:MediaRenderer:1\r\nST: urn:schemas-upnp-org:device:MediaRenderer:1\r\nDate: Tue, 24 Jan 2023 20:26:59 GMT\r\nDLNADeviceName.lge.com: %5bLG%5d%20webOS%20TV%20SM8200PLA\r\n\r\n` }] },
  ],
};

// ---------------------------------------------------------------- fuzz corpora
const nest = (n) => '['.repeat(n) + ']'.repeat(n);
files['fuzz-messages.json'] = {
  area: 'fuzz-messages',
  evidence: 'synthetic',
  description: 'TV-to-client text frames a parser must survive without crashing, hanging or leaking memory. "expect" says what a correct client does. Large inputs are described by a generator instead of being stored: {"repeat": unit, "count": n, "prefix": p, "suffix": s} expands to prefix + unit*count + suffix. The mock sends any case on request (ssap://mock/inject {"case": name}).',
  cases: [
    { name: 'truncated-json', text: '{"type":"response","id":"1","payload":{"returnValue":tr', expect: 'ignore-frame' },
    { name: 'not-json', text: 'HTTP/1.1 400 Bad Request', expect: 'ignore-frame' },
    { name: 'empty-text', text: '', expect: 'ignore-frame' },
    { name: 'json-array', text: '[]', expect: 'ignore-frame' },
    { name: 'json-string', text: '"response"', expect: 'ignore-frame' },
    { name: 'json-number', text: '42', expect: 'ignore-frame' },
    { name: 'json-null', text: 'null', expect: 'ignore-frame' },
    { name: 'type-not-string', text: '{"type":7,"id":"1","payload":{}}', expect: 'ignore-frame' },
    { name: 'type-missing', text: '{"id":"1","payload":{"returnValue":true}}', expect: 'ignore-frame' },
    { name: 'type-unknown', text: '{"type":"bogus","id":"1","payload":{}}', expect: 'ignore-frame' },
    { name: 'payload-not-object', text: '{"type":"response","id":"1","payload":"yes"}', expect: 'fail-request' },
    { name: 'payload-array', text: '{"type":"response","id":"1","payload":[1,2,3]}', expect: 'fail-request' },
    { name: 'payload-missing', text: '{"type":"response","id":"1"}', expect: 'treat-payload-as-empty' },
    { name: 'id-object', text: '{"type":"response","id":{"a":1},"payload":{}}', expect: 'ignore-frame' },
    { name: 'id-unknown', text: '{"type":"response","id":"no-such-request-99","payload":{"returnValue":true}}', expect: 'ignore-frame' },
    { name: 'error-not-string', text: '{"type":"error","id":"1","error":401,"payload":{}}', expect: 'fail-request' },
    { name: 'error-without-code', text: '{"type":"error","id":"1","error":"","payload":{}}', expect: 'fail-request' },
    { name: 'volume-wrong-types', text: '{"type":"response","id":"1","payload":{"volumeStatus":{"volume":"loud","muteStatus":"no","maxVolume":-5},"returnValue":true}}', expect: 'reject-field-values' },
    { name: 'volume-out-of-range', text: '{"type":"response","id":"1","payload":{"volumeStatus":{"volume":1e308,"maxVolume":100},"returnValue":true}}', expect: 'reject-field-values' },
    { name: 'socketPath-public-host', text: '{"type":"response","id":"1","payload":{"returnValue":true,"socketPath":"wss://203.0.113.7:3001/resources/0123456789abcdef0123456789abcdef01234567/netinput.pointer.sock"}}', expect: 'refuse-to-connect' },
    { name: 'socketPath-bad-scheme', text: '{"type":"response","id":"1","payload":{"returnValue":true,"socketPath":"file:///etc/passwd"}}', expect: 'refuse-to-connect' },
    { name: 'client-key-huge', generator: { prefix: '{"type":"registered","id":"register_0","payload":{"client-key":"', repeat: 'a', count: 100000, suffix: '"}}' }, expect: 'fail-pairing' },
    { name: 'client-key-not-string', text: '{"type":"registered","id":"register_0","payload":{"client-key":12345}}', expect: 'fail-pairing' },
    { name: 'deep-nesting', generator: { prefix: '{"type":"response","id":"1","payload":{"x":', repeat: '[', count: 100000, suffix: '}}' }, expect: 'ignore-frame' },
    { name: 'deep-nesting-closed', text: `{"type":"response","id":"1","payload":{"x":${nest(5000)}}}`, expect: 'ignore-frame-or-parse' },
    { name: 'long-string', generator: { prefix: '{"type":"response","id":"1","payload":{"returnValue":true,"appId":"', repeat: 'x', count: 1000000, suffix: '"}}' }, expect: 'reject-field-values' },
    { name: 'many-launch-points', generator: { prefix: '{"type":"response","id":"1","payload":{"returnValue":true,"launchPoints":[', repeat: '{"id":"a","title":"t"},', count: 50000, suffix: '{"id":"z","title":"t"}]}}' }, expect: 'cap-list' },
    { name: 'oversized-9mib', generator: { prefix: '{"type":"response","id":"1","payload":{"returnValue":true,"blob":"', repeat: 'A', count: 9437184, suffix: '"}}' }, expect: 'close-1009' },
    { name: 'duplicate-keys', text: '{"type":"response","type":"error","id":"1","id":"2","payload":{}}', expect: 'parse-deterministically' },
    { name: 'unicode-escapes', text: '{"type":"response","id":"1","payload":{"returnValue":true,"title":"\\u0000\\ud800\\udfff\\u202e"}}', expect: 'sanitize-display' },
    { name: 'lone-surrogate', text: '{"type":"response","id":"1","payload":{"returnValue":true,"title":"\\ud800"}}', expect: 'sanitize-display' },
    { name: 'bom-prefix', text: '﻿{"type":"response","id":"1","payload":{"returnValue":true}}', expect: 'ignore-frame-or-parse' },
    { name: 'trailing-garbage', text: '{"type":"response","id":"1","payload":{"returnValue":true}} trailing', expect: 'ignore-frame' },
    { name: 'number-overflow', text: '{"type":"response","id":"1","payload":{"returnValue":true,"volume":123456789012345678901234567890}}', expect: 'reject-field-values' },
    { name: 'negative-zero-and-exponent', text: '{"type":"response","id":"1","payload":{"returnValue":true,"volume":-0.0e0}}', expect: 'reject-field-values' },
  ],
};

files['fuzz-frames.json'] = {
  area: 'fuzz-frames',
  evidence: 'synthetic',
  description: 'RFC 6455 frame-level cases as hex bytes. "direction" tv-to-client: the mock can send them (ssap://mock/inject {"frame": name}); a client must fail the connection (close code in "expect"). client-to-tv: the mock must reject them the same way. Large payloads use a generator: {"header": hex, "payloadByte": hex, "payloadLength": n}.',
  cases: [
    { name: 'tv.masked-frame', direction: 'tv-to-client', hex: '8185' + '01020304' + Buffer.from([...Buffer.from('hello')].map((b, i) => b ^ [1, 2, 3, 4][i % 4])).toString('hex'), expect: 'close-1002', note: 'server frames must not be masked' },
    { name: 'tv.reserved-opcode', direction: 'tv-to-client', hex: '8300', expect: 'close-1002' },
    { name: 'tv.rsv1-set', direction: 'tv-to-client', hex: 'c1027b7d', expect: 'close-1002', note: 'no extension was negotiated' },
    { name: 'tv.control-too-long', direction: 'tv-to-client', hex: '897e007e' + '00'.repeat(126), expect: 'close-1002', note: 'ping with 126-byte payload' },
    { name: 'tv.fragmented-ping', direction: 'tv-to-client', hex: '0900', expect: 'close-1002' },
    { name: 'tv.continuation-without-start', direction: 'tv-to-client', hex: '80027b7d', expect: 'close-1002' },
    { name: 'tv.new-message-inside-fragmented', direction: 'tv-to-client', hex: '01017b' + '01017d', expect: 'close-1002' },
    { name: 'tv.invalid-utf8', direction: 'tv-to-client', hex: '8104c3287b7d', expect: 'close-1007' },
    { name: 'tv.binary-frame', direction: 'tv-to-client', hex: '8203010203', expect: 'ignore-or-close-1003', note: 'SSAP is text only' },
    { name: 'tv.length-64bit-msb', direction: 'tv-to-client', hex: '817f8000000000000000', expect: 'close-1002', note: 'most significant bit of a 64-bit length must be 0' },
    { name: 'tv.length-not-minimal', direction: 'tv-to-client', hex: '817e00027b7d', expect: 'accept-or-close-1002', note: '16-bit length used for 2 bytes (RFC says minimal encoding MUST be used)' },
    { name: 'tv.truncated-header', direction: 'tv-to-client', hex: '81', then: 'tcp-close', expect: 'connection-error' },
    { name: 'tv.truncated-payload', direction: 'tv-to-client', hex: '810a7b2274797065', then: 'tcp-close', expect: 'connection-error' },
    { name: 'tv.close-invalid-code', direction: 'tv-to-client', hex: '880203ed', expect: 'close-1002', note: 'close code 1005 must not be sent' },
    { name: 'tv.close-1byte-payload', direction: 'tv-to-client', hex: '880103', expect: 'close-1002' },
    { name: 'tv.oversized-announced', direction: 'tv-to-client', generator: { header: '817f0000000000900000', payloadByte: '41', payloadLength: 9437184 }, expect: 'close-1009', note: '9 MiB text frame, above the 8 MiB main-socket limit' },
    { name: 'tv.unsolicited-pong', direction: 'tv-to-client', hex: '8a00', expect: 'ignore' },
    { name: 'tv.ping-with-payload', direction: 'tv-to-client', hex: '890474657374', expect: 'pong-same-payload' },
    { name: 'client.unmasked-frame', direction: 'client-to-tv', hex: '81027b7d', expect: 'close-1002', note: 'client frames must be masked' },
    { name: 'client.reserved-opcode', direction: 'client-to-tv', hex: '8b80' + '00000000', expect: 'close-1002' },
    { name: 'client.invalid-utf8', direction: 'client-to-tv', hex: '8182' + '00000000' + 'c328', expect: 'close-1007' },
    { name: 'client.oversized', direction: 'client-to-tv', generator: { header: '81ff0000000000200000' + '00000000', payloadByte: '41', payloadLength: 2097152 }, expect: 'close-1009', note: '2 MiB text frame, above the mock\'s 1 MiB inbound limit' },
    { name: 'client.control-too-long', direction: 'client-to-tv', hex: '89fe007e' + '00000000' + '00'.repeat(126), expect: 'close-1002' },
    { name: 'client.continuation-without-start', direction: 'client-to-tv', hex: '8082' + '00000000' + '7b7d', expect: 'close-1002' },
  ],
};

// ---------------------------------------------------------------- serializer
function fmt(v, indent = '', key = '') {
  const compact = JSON.stringify(v);
  const inline = indent.length + key.length + compact.length <= 110;
  if (v === null || typeof v !== 'object' || inline) return compact;
  const next = indent + '  ';
  if (Array.isArray(v)) {
    return '[\n' + v.map((x) => next + fmt(x, next)).join(',\n') + '\n' + indent + ']';
  }
  const entries = Object.entries(v);
  return '{\n' + entries.map(([k, x]) => `${next}${JSON.stringify(k)}: ${fmt(x, next, JSON.stringify(k) + ': ')}`).join(',\n') + '\n' + indent + '}';
}
// Steps and fuzz cases stay on one line each so frames read like captures.
function renderFixture(body) {
  const doc = { schema: SCHEMA, brand: 'lg', ...body };
  let out = '{\n';
  const keys = Object.keys(doc);
  keys.forEach((k, ki) => {
    const v = doc[k];
    if (k === 'cases') {
      out += '  "cases": [\n';
      v.forEach((c, ci) => {
        out += '    {\n';
        const ck = Object.keys(c);
        ck.forEach((kk, kki) => {
          const vv = c[kk];
          let s;
          if (kk === 'steps') {
            s = '[\n' + vv.map((st) => '        ' + JSON.stringify(st)).join(',\n') + '\n      ]';
          } else {
            s = fmt(vv, '      ', JSON.stringify(kk) + ': ');
          }
          out += `      ${JSON.stringify(kk)}: ${s}${kki < ck.length - 1 ? ',' : ''}\n`;
        });
        out += `    }${ci < v.length - 1 ? ',' : ''}\n`;
      });
      out += `  ]${ki < keys.length - 1 ? ',' : ''}\n`;
    } else {
      out += `  ${JSON.stringify(k)}: ${fmt(v, '  ', JSON.stringify(k) + ': ')}${ki < keys.length - 1 ? ',' : ''}\n`;
    }
  });
  out += '}\n';
  JSON.parse(out); // sanity
  return out;
}

// manifest.json: the manifest itself, not a list of cases.
const manifestDoc = {
  schema: SCHEMA, brand: 'lg', area: 'manifest',
  description: 'The register manifest Telemote ships for LG webOS: unsigned (no signed block, no signatures, nothing copied from LG\'s app). Every Telemote register frame in handshake.json embeds exactly this object. Rationale: docs/protocols/lg.md section 6.',
  sources: [S.connectsdkClient, S.connectsdkDevice, S.bscpyManifest, S.lgtv2i52],
  manifest: MANIFEST,
};

/** File name -> exact file content, for every generated fixture file. */
export function generateFixtures() {
  const out = new Map();
  for (const [name, body] of Object.entries(files)) out.set(name, renderFixture(body));
  out.set('manifest.json', fmt(manifestDoc) + '\n');
  return out;
}

/** Names of the files in dir that differ from (or are missing compared with) the generator output. */
export function checkFixtures(dir = DEFAULT_OUT) {
  const stale = [];
  for (const [name, content] of generateFixtures()) {
    const path = join(dir, name);
    if (!existsSync(path) || readFileSync(path, 'utf8') !== content) stale.push(name);
  }
  return stale;
}

if (process.argv[1] && import.meta.url === pathToFileURL(resolve(process.argv[1])).href) {
  const args = process.argv.slice(2);
  const outIndex = args.indexOf('--out');
  const dir = outIndex >= 0 ? resolve(args[outIndex + 1] ?? '') : DEFAULT_OUT;
  if (args.includes('--check')) {
    const stale = checkFixtures(dir);
    if (stale.length) {
      console.error(`stale fixture files in ${dir}: ${stale.join(', ')}\nrun: node tools/mock-tvs/lg/gen-fixtures.mjs`);
      process.exit(1);
    }
    console.log(`all ${generateFixtures().size} fixture files are up to date`);
  } else {
    mkdirSync(dir, { recursive: true });
    const generated = generateFixtures();
    for (const [name, content] of generated) writeFileSync(join(dir, name), content);
    console.log(`wrote ${generated.size} files to ${dir}`);
  }
}
