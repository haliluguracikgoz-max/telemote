// XML bodies in the shape Roku devices return: `<?xml ... ?>` declaration with a space before `?>`,
// attributes in alphabetical order, empty values as self-closing elements, `&`, `<`, `>` escaped in
// text (an apostrophe stays literal, as in published captures). Indentation is a tab per level;
// whitespace between elements is not significant and clients must not depend on it.

export const XML_DECLARATION = '<?xml version="1.0" encoding="UTF-8" ?>\n';

export function escapeText(value) {
  return String(value).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;');
}

export function escapeAttr(value) {
  return escapeText(value).replace(/"/g, '&quot;');
}

function attrs(object) {
  return Object.keys(object)
    .filter((key) => object[key] !== undefined && object[key] !== null)
    .sort()
    .map((key) => ` ${key}="${escapeAttr(object[key])}"`)
    .join('');
}

function leaf(indent, name, value) {
  const pad = '\t'.repeat(indent);
  return value === '' ? `${pad}<${name}/>\n` : `${pad}<${name}>${escapeText(value)}</${name}>\n`;
}

function appElement(indent, tag, app) {
  const pad = '\t'.repeat(indent);
  return `${pad}<${tag}${attrs({ id: app.id, subtype: app.subtype, type: app.type, version: app.version })}>${escapeText(app.name)}</${tag}>\n`;
}

/** GET /query/device-info */
export function deviceInfoXml(fields) {
  return XML_DECLARATION + '<device-info>\n' + fields.map(([name, value]) => leaf(1, name, value)).join('') + '</device-info>\n';
}

/** GET /query/apps */
export function appsXml(apps) {
  if (apps.length === 0) return XML_DECLARATION + '<apps/>\n';
  return XML_DECLARATION + '<apps>\n' + apps.map((app) => appElement(1, 'app', app)).join('') + '</apps>\n';
}

/** GET /query/active-app. `app` null means the home screen: `<app>Roku</app>` without an id. */
export function activeAppXml(app, screensaver) {
  let body = XML_DECLARATION + '<active-app>\n';
  body += app ? appElement(1, 'app', app) : '\t<app>Roku</app>\n';
  if (screensaver) body += appElement(1, 'screensaver', screensaver);
  return body + '</active-app>\n';
}

/** GET /query/media-player */
export function mediaPlayerXml(media, app) {
  if (!media || media.state === 'close' || !app) {
    return XML_DECLARATION + '<player error="false" state="close">\n\t<is_live>false</is_live>\n</player>\n';
  }
  const lines = [
    `\t<plugin${attrs({ bandwidth: '25000000 bps', id: app.id, name: app.name })}/>\n`,
    `\t<format${attrs({ audio: 'eac3', captions: 'none', container: 'hls', drm: 'widevine', video: 'hevc', video_res: '3840x2160' })}/>\n`,
    `\t<buffering${attrs({ current: '1000', max: '1000', target: '0' })}/>\n`,
    `\t<new_stream${attrs({ speed: '128000 bps' })}/>\n`,
    `\t<position>${media.positionMs} ms</position>\n`,
    `\t<duration>${media.durationMs} ms</duration>\n`,
    `\t<is_live>${media.isLive ? 'true' : 'false'}</is_live>\n`,
    `\t<runtime>${media.durationMs} ms</runtime>\n`,
    `\t<stream_segment${attrs({ bitrate: '15000000', media_sequence: '1', segment_type: 'mux', time: String(media.positionMs) })}/>\n`,
  ];
  return XML_DECLARATION + `<player${attrs({ error: 'false', state: media.state })}>\n` + lines.join('') + '</player>\n';
}

/** GET /query/tv-channels */
export function tvChannelsXml(channels) {
  if (channels.length === 0) return XML_DECLARATION + '<tv-channels/>\n';
  let body = XML_DECLARATION + '<tv-channels>\n';
  for (const ch of channels) {
    body +=
      '\t<channel>\n' +
      leaf(2, 'number', ch.number) +
      leaf(2, 'name', ch.name) +
      leaf(2, 'type', ch.type) +
      leaf(2, 'user-hidden', ch.userHidden ? 'true' : 'false') +
      '\t</channel>\n';
  }
  return body + '</tv-channels>\n';
}

/** GET /query/tv-active-channel. Program data only while the tuner input is active. */
export function tvActiveChannelXml(channel, tunerActive) {
  if (!channel) return XML_DECLARATION + '<tv-channel/>\n';
  let body =
    XML_DECLARATION +
    '<tv-channel>\n\t<channel>\n' +
    leaf(2, 'number', channel.number) +
    leaf(2, 'name', channel.name) +
    leaf(2, 'type', channel.type) +
    leaf(2, 'user-hidden', channel.userHidden ? 'true' : 'false') +
    leaf(2, 'active-input', tunerActive ? 'true' : 'false');
  if (tunerActive) {
    body +=
      leaf(2, 'signal-state', 'valid') +
      leaf(2, 'signal-mode', '1080i') +
      leaf(2, 'signal-quality', '87') +
      leaf(2, 'signal-strength', '-52') +
      leaf(2, 'program-title', 'Evening News') +
      leaf(2, 'program-description', 'Local headlines, weather & sports.') +
      leaf(2, 'program-ratings', 'TV-G') +
      leaf(2, 'program-analog-audio', 'none') +
      leaf(2, 'program-digital-audio', 'stereo') +
      leaf(2, 'program-audio-languages', 'eng spa') +
      leaf(2, 'program-audio-formats', 'AC3') +
      leaf(2, 'program-audio-language', 'eng') +
      leaf(2, 'program-audio-format', 'AC3') +
      leaf(2, 'program-has-cc', 'true');
  }
  return body + '\t</channel>\n</tv-channel>\n';
}

/** GET /query/audio-device (Roku OS 16.1+). Only the documented <global> part is modelled. */
export function audioDeviceXml(volume, muted) {
  return (
    XML_DECLARATION +
    '<audio-device>\n\t<global>\n' +
    leaf(2, 'muted', muted ? 'true' : 'false') +
    leaf(2, 'volume', String(volume)) +
    '\t</global>\n</audio-device>\n'
  );
}

/** GET / (UPnP root device description; deviceType matches Home Assistant's SSDP matcher). */
export function rootDescriptionXml({ friendlyName, modelName, modelNumber, serialNumber, udn }) {
  return (
    XML_DECLARATION +
    '<root xmlns="urn:schemas-upnp-org:device-1-0">\n' +
    '\t<specVersion>\n' +
    leaf(2, 'major', '1') +
    leaf(2, 'minor', '0') +
    '\t</specVersion>\n' +
    '\t<device>\n' +
    leaf(2, 'deviceType', 'urn:roku-com:device:player:1-0') +
    leaf(2, 'friendlyName', friendlyName) +
    leaf(2, 'manufacturer', 'Roku') +
    leaf(2, 'manufacturerURL', 'https://www.roku.com/') +
    leaf(2, 'modelDescription', 'Roku Streaming Player Network Media') +
    leaf(2, 'modelName', modelName) +
    leaf(2, 'modelNumber', modelNumber) +
    leaf(2, 'modelURL', 'https://www.roku.com/') +
    leaf(2, 'serialNumber', serialNumber) +
    leaf(2, 'UDN', `uuid:${udn}`) +
    '\t\t<serviceList>\n' +
    '\t\t\t<service>\n' +
    leaf(4, 'serviceType', 'urn:roku-com:service:ecp:1') +
    leaf(4, 'serviceId', 'urn:roku-com:serviceId:ecp1-0') +
    leaf(4, 'controlURL', '') +
    leaf(4, 'eventSubURL', '') +
    leaf(4, 'SCPDURL', 'ecp_SCPD.xml') +
    '\t\t\t</service>\n' +
    '\t\t\t<service>\n' +
    leaf(4, 'serviceType', 'urn:dial-multiscreen-org:service:dial:1') +
    leaf(4, 'serviceId', 'urn:dial-multiscreen-org:serviceId:dial1-0') +
    leaf(4, 'controlURL', '') +
    leaf(4, 'eventSubURL', '') +
    leaf(4, 'SCPDURL', 'dial_SCPD.xml') +
    '\t\t\t</service>\n' +
    '\t\t</serviceList>\n' +
    '\t</device>\n' +
    '</root>\n'
  );
}
