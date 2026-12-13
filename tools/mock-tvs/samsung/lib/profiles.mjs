// Device profiles of the mock Samsung TV.
//
// Every identifier here (UUIDs, MACs, BSSIDs, IPs, names) is a synthetic test value. MACs are
// locally administered (02:...). Model codes follow the "YY_CODENAME_..." shape documented in
// docs/protocols/samsung.md §1; the codenames themselves are made up.
//
// Behaviour switches per profile are documented in tools/mock-tvs/samsung/README.md. Where no
// source exists for a behaviour, the choice is marked [M] (modelled) in the docs.

export const CHANNEL_PATH = '/api/v2/channels/samsung.remote.control';

// 1x1 PNG served for every known app icon (generated for these fixtures, no third-party data).
export const ICON_PNG_BASE64 =
  'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR42mOQz78IAAIQAWAOIY8qAAAAAElFTkSuQmCC';

export const NOT_FOUND_BODY = Object.freeze({ code: 404, message: 'Not found error.', status: 404 });

const ISSUPPORT_KEYS_BASE = {
  DMP_DRM_PLAYREADY: 'false',
  DMP_DRM_WIDEVINE: 'false',
  DMP_available: 'true',
  EDEN_available: 'true',
  ImeSyncedSupport: 'true',
  TokenAuthSupport: 'true',
  remote_available: 'true',
  remote_fourDirections: 'true',
  remote_touchPad: 'true',
  remote_voiceControl: 'true',
};

// isSupport is a JSON object encoded as a string, with a trailing newline (docs §3).
function isSupportString(frameTV) {
  const obj = { ...ISSUPPORT_KEYS_BASE, FrameTVSupport: frameTV ? 'true' : 'false' };
  const sorted = Object.fromEntries(Object.keys(obj).sort().map((k) => [k, obj[k]]));
  return `${JSON.stringify(sorted)}\n`;
}

function app(appId, name, appType, version) {
  return {
    appId,
    name,
    appType,
    version,
    iconPath: `/opt/share/webappservice/apps_icon/FirstScreen/${appId}/250x250.png`,
  };
}

const YOUTUBE = app('111299001912', 'YouTube', 2, '2.4.1');
const NETFLIX_OLD = app('11101200001', 'Netflix', 2, '5.2.3');
const NETFLIX_NEW = app('3201907018807', 'Netflix', 2, '6.0.1');
const PRIME_VIDEO = app('3201512006785', 'Prime Video', 2, '3.1.0');
const DISNEY_PLUS = app('3201901017640', 'Disney+', 2, '1.9.0');
const BROWSER = app('org.tizen.browser', 'Internet', 4, '9.0.2');

// Common device fields shared by all Tizen-era samples (docs §3).
function baseDevice(p, ctx) {
  return {
    countryCode: 'GB',
    description: 'Samsung DTV RCR',
    developerIP: '0.0.0.0',
    developerMode: '0',
    duid: p.uuid,
    firmwareVersion: 'Unknown',
    id: p.uuid,
    ip: ctx.host,
    model: p.model,
    modelName: p.modelName,
    name: ctx.tvName ?? p.tvName,
    networkType: p.networkType,
    resolution: '3840x2160',
    smartHubAgreement: 'true',
    ssid: p.networkType === 'wired' ? '' : '02:00:00:aa:bb:01',
    type: 'Samsung SmartTV',
    udn: p.uuid,
    wifiMac: ctx.mac,
  };
}

function modernFlags(p) {
  return {
    FrameTVSupport: p.frame ? 'true' : 'false',
    GamePadSupport: 'true',
    ImeSyncedSupport: 'true',
    OS: 'Tizen',
    TokenAuthSupport: 'true',
    VoiceSupport: 'true',
  };
}

/**
 * Builds the GET /api/v2/ body.
 * ctx: { host, httpPort, httpsPort, scheme: 'http'|'https', power: 'on'|'standby', mac, tvName }
 */
export function buildDeviceInfo(p, ctx) {
  const device = { ...baseDevice(p, ctx) };
  if (p.msfVersion) device.msfVersion = p.msfVersion;
  if (p.tokenAuth) Object.assign(device, modernFlags(p));
  if (p.powerStateKey) device.PowerState = ctx.power === 'on' ? 'on' : 'standby';
  const uri = ctx.scheme === 'https'
    ? `https://${ctx.host}:${ctx.httpsPort}/api/v2/`
    : `http://${ctx.host}:${ctx.httpPort}/api/v2/`;
  const body = {
    device,
    id: p.uuid,
    name: ctx.tvName ?? p.tvName,
    remote: '1.0',
    type: 'Samsung SmartTV',
    uri,
    version: p.version,
  };
  if (p.tokenAuth) body.isSupport = isSupportString(p.frame);
  return body;
}

/**
 * Behaviour switches:
 *  tokenAuth      8002 uses the token flow (TokenAuthSupport "true")
 *  https          port 8002 (TLS) is available
 *  port8001       'prompt' (name-based Allow prompt, no token) | 'open' (no prompt) | 'unauthorized'
 *  encryptedOnly  every ms.remote.control is answered with ms.error (pre-Tizen pairing needed)
 *  appList        answers ed.installedApp.get
 *  launchAck      answers ed.apps.launch with {"data": 200|404}
 *  preEvents      events sent before the authorization result on the token port
 *  powerStateKey  device.PowerState is present
 *  frame          KEY_POWER click toggles Art Mode; a long press switches off
 */
export const PROFILES = Object.freeze({
  2015: {
    year: 2015,
    summary: '2015 J-series: info endpoint works, remote control needs the encrypted PIN flow (unsupported)',
    uuid: 'uuid:530f3263-5125-4654-af5e-84bb4296e577',
    model: '15_HAWKM_UHD_2D',
    modelName: 'UE48JU6400',
    tvName: '[TV] Samsung 6 Series (48)',
    networkType: 'wireless',
    version: '2.0.25',
    msfVersion: '2.0.25',
    tokenAuth: false,
    https: false,
    port8001: 'open',
    encryptedOnly: true,
    appList: false,
    launchAck: false,
    preEvents: [],
    powerStateKey: false,
    frame: false,
    apps: [YOUTUBE],
  },
  2016: {
    year: 2016,
    summary: '2016 K-series: no token support, name-based Allow prompt on 8001 (and 8002 without token)',
    uuid: 'uuid:d1c2402e-83c1-483c-8867-f6bc90bd5d00',
    model: '16_JAZZM_UHD_BASIC',
    modelName: 'UE49KU6400',
    tvName: '[TV] Samsung 6 Series (49)',
    networkType: 'wired',
    version: '2.1.0',
    msfVersion: '2.1.0',
    tokenAuth: false,
    https: true,
    port8001: 'prompt',
    encryptedOnly: false,
    appList: true,
    launchAck: true,
    preEvents: [],
    powerStateKey: false,
    frame: false,
    apps: [YOUTUBE, NETFLIX_OLD, BROWSER],
  },
  2017: {
    year: 2017,
    summary: '2017 M-series: token flow on 8002, no PowerState, answers the app list',
    uuid: 'uuid:3f688ac0-3687-4145-b4ff-da4c40c6eb6d',
    model: '17_KANTM_UHD',
    modelName: 'UE55MU6400',
    tvName: '[TV] Samsung 6 Series (55)',
    networkType: 'wireless',
    version: '2.0.25',
    tokenAuth: true,
    https: true,
    port8001: 'prompt',
    encryptedOnly: false,
    appList: true,
    launchAck: true,
    preEvents: [],
    powerStateKey: false,
    frame: false,
    apps: [YOUTUBE, NETFLIX_OLD, PRIME_VIDEO, BROWSER],
  },
  2020: {
    year: 2020,
    summary: '2020 Q-series: token flow, PowerState, ignores ed.installedApp.get',
    uuid: 'uuid:687c3c28-b68e-4a1d-9e6b-53f30b319fee',
    model: '20_NIKEM_UHD',
    modelName: 'QE55Q80TATXXU',
    tvName: '[TV] Samsung Q80 Series (55)',
    networkType: 'wireless',
    version: '2.0.25',
    tokenAuth: true,
    https: true,
    port8001: 'prompt',
    encryptedOnly: false,
    appList: false,
    launchAck: true,
    preEvents: [],
    powerStateKey: true,
    frame: false,
    apps: [YOUTUBE, NETFLIX_NEW, PRIME_VIDEO, BROWSER],
  },
  'frame-2022': {
    year: 2022,
    summary: '2022 The Frame: touch events before ms.channel.connect, 8001 unauthorized, Art Mode on KEY_POWER',
    uuid: 'uuid:ecbac3bb-60c7-41fa-aa33-d4d6da7effc0',
    model: '22_PONTM_FTV',
    modelName: 'QE55LS03BAUXXU',
    tvName: '[TV] Samsung The Frame (55)',
    networkType: 'wireless',
    version: '2.0.25',
    tokenAuth: true,
    https: true,
    port8001: 'unauthorized',
    encryptedOnly: false,
    appList: false,
    launchAck: false,
    preEvents: ['ms.remote.touchEnable', 'ms.remote.touchEnable', 'ms.remote.touchDisable'],
    powerStateKey: true,
    frame: true,
    apps: [YOUTUBE, NETFLIX_NEW, DISNEY_PLUS, BROWSER],
  },
});

export const PROFILE_NAMES = Object.freeze(Object.keys(PROFILES));
