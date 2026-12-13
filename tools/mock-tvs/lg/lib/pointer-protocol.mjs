// Pointer input socket text protocol (docs/protocols/lg.md section 9.2). Each WebSocket text frame
// is one message: "key:value" lines separated by "\n" and terminated by an empty line.
// The parser is strict on purpose: the mock records anything a correct client must never send.

export const MAX_BUTTON_NAME_LENGTH = 32;
const BUTTON_NAME = /^[A-Z0-9_]+$/;
const KEY = /^[a-z]{1,16}$/;
const NUMBER = /^-?\d{1,9}(?:\.\d{1,9})?$/;

const ALLOWED_KEYS = {
  button: ['name'],
  move: ['dx', 'dy', 'down'],
  click: [],
  scroll: ['dx', 'dy'],
};

/** Returns {message} for a valid message or {error} with a short reason. */
export function parsePointerMessage(text) {
  if (typeof text !== 'string' || text === '') return { error: 'empty frame' };
  if (text.includes('\r')) return { error: 'CRLF line endings' };
  if (!text.endsWith('\n\n')) return { error: 'missing terminating empty line' };
  const body = text.slice(0, -2);
  if (body === '') return { error: 'no fields' };
  const fields = new Map();
  for (const line of body.split('\n')) {
    if (line === '') return { error: 'empty line inside message' };
    const colon = line.indexOf(':');
    if (colon <= 0) return { error: 'line without key' };
    const key = line.slice(0, colon);
    if (!KEY.test(key)) return { error: 'invalid key' };
    if (fields.has(key)) return { error: 'duplicate key' };
    fields.set(key, line.slice(colon + 1));
  }
  const type = fields.get('type');
  if (type === undefined) return { error: 'missing type' };
  if (!Object.hasOwn(ALLOWED_KEYS, type)) return { error: 'unknown type' };
  const allowed = ALLOWED_KEYS[type];
  for (const key of fields.keys()) {
    if (key !== 'type' && !allowed.includes(key)) return { error: `unexpected key ${key}` };
  }
  switch (type) {
    case 'button': {
      const name = fields.get('name');
      if (name === undefined || name === '') return { error: 'button without name' };
      if (name.length > MAX_BUTTON_NAME_LENGTH) return { error: 'over-long button name' };
      if (!BUTTON_NAME.test(name)) return { error: 'invalid button name' };
      return { message: { type, name } };
    }
    case 'move': {
      const dx = numberField(fields, 'dx');
      if (typeof dx === 'string') return { error: dx };
      const dy = numberField(fields, 'dy');
      if (typeof dy === 'string') return { error: dy };
      const down = fields.get('down') ?? '0';
      if (down !== '0' && down !== '1') return { error: 'invalid down' };
      return { message: { type, dx, dy, down: Number(down) } };
    }
    case 'scroll': {
      const dx = numberField(fields, 'dx');
      if (typeof dx === 'string') return { error: dx };
      const dy = numberField(fields, 'dy');
      if (typeof dy === 'string') return { error: dy };
      return { message: { type, dx, dy } };
    }
    default:
      return { message: { type } };
  }
}

function numberField(fields, key) {
  const raw = fields.get(key);
  if (raw === undefined) return `missing ${key}`;
  if (!NUMBER.test(raw)) return `non-numeric ${key}`;
  return Number(raw);
}

/** Canonical encoding (what Telemote's encoder must produce). */
export function encodePointerMessage(message) {
  switch (message.type) {
    case 'button':
      return `type:button\nname:${message.name}\n\n`;
    case 'move':
      return `type:move\ndx:${message.dx}\ndy:${message.dy}\ndown:${message.down ? 1 : 0}\n\n`;
    case 'click':
      return 'type:click\n\n';
    case 'scroll':
      return `type:scroll\ndx:${message.dx}\ndy:${message.dy}\n\n`;
    default:
      throw new Error(`unknown pointer message type ${message.type}`);
  }
}
