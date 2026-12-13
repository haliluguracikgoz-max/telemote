// Hand-written, schema-driven protobuf binary codec (no dependencies).
//
// Message values are plain objects keyed by proto field names. Representation:
//   int32/sint32/sfixed32/uint32/fixed32 -> number; 64-bit integers -> bigint; float/double -> number;
//   bool -> boolean; string -> string; bytes -> Buffer; enum -> value name (number if unknown);
//   message -> object; repeated -> array.
// Unknown fields are kept in obj[UNKNOWN] as [{ field, wireType, raw }] and written back unchanged.
//
// The decoder is strict and defensive: bounded varints, bounded nesting, valid UTF-8, no groups,
// wire types checked against the schema, proto2 required fields checked unless { partial: true }.

export const UNKNOWN = Symbol('unknownFields');

export const WireType = Object.freeze({ VARINT: 0, I64: 1, LEN: 2, SGROUP: 3, EGROUP: 4, I32: 5 });

export class ProtoDecodeError extends Error {
  constructor(code, message) {
    super(`${code}: ${message}`);
    this.code = code;
  }
}

const utf8 = new TextDecoder('utf-8', { fatal: true, ignoreBOM: true });

// ---------------------------------------------------------------- varints

/** Encodes an unsigned or signed integer (number or bigint) as a varint (negative -> 10 bytes). */
export function encodeVarint(value) {
  let v = BigInt.asUintN(64, BigInt(value));
  const out = [];
  do {
    let byte = Number(v & 0x7fn);
    v >>= 7n;
    if (v !== 0n) byte |= 0x80;
    out.push(byte);
  } while (v !== 0n);
  return Buffer.from(out);
}

/**
 * Decodes a varint at buf[offset]. Returns { value: bigint (uint64), length } or throws.
 * At most 10 bytes; bits above 64 are discarded, as protobuf runtimes do.
 */
export function decodeVarint(buf, offset = 0) {
  let result = 0n;
  let shift = 0n;
  for (let i = 0; i < 10; i++) {
    if (offset + i >= buf.length) throw new ProtoDecodeError('truncated', 'varint runs past the end of the buffer');
    const byte = buf[offset + i];
    result |= BigInt(byte & 0x7f) << shift;
    if ((byte & 0x80) === 0) return { value: BigInt.asUintN(64, result), length: i + 1 };
    shift += 7n;
  }
  throw new ProtoDecodeError('varint_too_long', 'varint longer than 10 bytes');
}

// ---------------------------------------------------------------- helpers

const VARINT_TYPES = new Set(['int32', 'int64', 'uint32', 'uint64', 'sint32', 'sint64', 'bool', 'enum']);
const I32_TYPES = new Set(['fixed32', 'sfixed32', 'float']);
const I64_TYPES = new Set(['fixed64', 'sfixed64', 'double']);

function wireTypeOf(field) {
  const t = field.kind === 'enum' ? 'enum' : field.type;
  if (field.kind === 'message' || t === 'string' || t === 'bytes') return WireType.LEN;
  if (VARINT_TYPES.has(t)) return WireType.VARINT;
  if (I32_TYPES.has(t)) return WireType.I32;
  if (I64_TYPES.has(t)) return WireType.I64;
  throw new Error(`no wire type for ${t}`);
}

function tag(number, wireType) {
  return encodeVarint((BigInt(number) << 3n) | BigInt(wireType));
}

function zigzagEncode(v, bits) {
  const b = BigInt(v);
  return BigInt.asUintN(bits, (b << 1n) ^ (b >> BigInt(bits - 1)));
}

function zigzagDecode(u) {
  return (u >> 1n) ^ -(u & 1n);
}

function isDefaultScalar(schema, field, value) {
  if (value === undefined || value === null) return true;
  if (field.kind === 'enum') return value === 0 || value === schema.enumType(field.typeName).byNumber.get(0);
  switch (field.type) {
    case 'string': return value === '';
    case 'bytes': return value.length === 0;
    case 'bool': return value === false;
    default: return value === 0 || value === 0n;
  }
}

function enumNumber(schema, field, value) {
  if (typeof value === 'number') return value;
  const e = schema.enumType(field.typeName);
  if (!e.values.has(value)) throw new Error(`${field.name}: unknown enum value ${value} for ${field.typeName}`);
  return e.values.get(value);
}

function encodeScalarValue(schema, field, value) {
  const t = field.kind === 'enum' ? 'enum' : field.type;
  switch (t) {
    case 'enum': return encodeVarint(enumNumber(schema, field, value));
    case 'int32': case 'int64': return encodeVarint(value);
    case 'uint32': return encodeVarint(BigInt.asUintN(32, BigInt(value)));
    case 'uint64': return encodeVarint(BigInt.asUintN(64, BigInt(value)));
    case 'sint32': return encodeVarint(zigzagEncode(value, 32));
    case 'sint64': return encodeVarint(zigzagEncode(value, 64));
    case 'bool': return encodeVarint(value ? 1 : 0);
    case 'fixed32': case 'sfixed32': { const b = Buffer.alloc(4); b.writeUInt32LE(Number(BigInt.asUintN(32, BigInt(value)))); return b; }
    case 'fixed64': case 'sfixed64': { const b = Buffer.alloc(8); b.writeBigUInt64LE(BigInt.asUintN(64, BigInt(value))); return b; }
    case 'float': { const b = Buffer.alloc(4); b.writeFloatLE(value); return b; }
    case 'double': { const b = Buffer.alloc(8); b.writeDoubleLE(value); return b; }
    case 'string': { const s = Buffer.from(value, 'utf8'); return Buffer.concat([encodeVarint(s.length), s]); }
    case 'bytes': { const s = Buffer.from(value); return Buffer.concat([encodeVarint(s.length), s]); }
    default: throw new Error(`cannot encode ${t}`);
  }
}

// ---------------------------------------------------------------- encode

/** Encodes obj as message typeName. Fields are written in field-number order; unknown fields last. */
export function encodeMessage(schema, typeName, obj) {
  return encodeInner(schema, schema.message(typeName), obj ?? {});
}

function encodeInner(schema, message, obj) {
  for (const key of Object.keys(obj)) {
    if (!message.byName.has(key)) throw new Error(`${message.fullName} has no field ${key}`);
  }
  const parts = [];
  for (const field of message.fields) {
    const value = obj[field.name];
    if (value === undefined || value === null) continue;
    if (field.repeated) {
      if (!Array.isArray(value)) throw new Error(`${message.fullName}.${field.name} must be an array`);
      if (value.length === 0) continue;
      if (field.packed) {
        const body = Buffer.concat(value.map((v) => encodeScalarValue(schema, field, v)));
        parts.push(tag(field.number, WireType.LEN), encodeVarint(body.length), body);
      } else {
        for (const v of value) parts.push(encodeField(schema, field, v));
      }
      continue;
    }
    if (field.implicitPresence && isDefaultScalar(schema, field, value)) continue;
    parts.push(encodeField(schema, field, value));
  }
  for (const u of obj[UNKNOWN] ?? []) parts.push(u.raw);
  return Buffer.concat(parts);
}

function encodeField(schema, field, value) {
  if (field.kind === 'message') {
    const body = encodeInner(schema, schema.message(field.typeName), value);
    return Buffer.concat([tag(field.number, WireType.LEN), encodeVarint(body.length), body]);
  }
  return Buffer.concat([tag(field.number, wireTypeOf(field)), encodeScalarValue(schema, field, value)]);
}

// ---------------------------------------------------------------- decode

/**
 * Decodes buf as message typeName.
 * @param {object} [options]
 * @param {number} [options.maxDepth=32] maximum message nesting depth (the outer message is depth 1)
 * @param {boolean} [options.partial=false] skip the proto2 required-field check
 */
export function decodeMessage(schema, typeName, buf, options = {}) {
  const opts = { maxDepth: options.maxDepth ?? 32, partial: options.partial ?? false };
  const view = Buffer.isBuffer(buf) ? buf : Buffer.from(buf);
  return decodeInner(schema, schema.message(typeName), view, 0, view.length, 1, opts);
}

function decodeInner(schema, message, buf, start, end, depth, opts) {
  if (depth > opts.maxDepth) throw new ProtoDecodeError('max_depth', `message nesting deeper than ${opts.maxDepth}`);
  const obj = {};
  let pos = start;
  while (pos < end) {
    const fieldStart = pos;
    const t = decodeVarint(buf.subarray(0, end), pos);
    pos += t.length;
    if (t.value > 0xffffffffn) throw new ProtoDecodeError('invalid_tag', 'tag does not fit in 32 bits');
    const number = Number(t.value >> 3n);
    const wireType = Number(t.value & 7n);
    if (number === 0) throw new ProtoDecodeError('invalid_field_number', 'field number 0');
    if (wireType === WireType.SGROUP || wireType === WireType.EGROUP) {
      throw new ProtoDecodeError('group_not_supported', `groups are not used by this protocol (field ${number})`);
    }
    if (wireType > 5) throw new ProtoDecodeError('invalid_wire_type', `wire type ${wireType} (field ${number})`);
    const field = message.byNumber.get(number);
    const { valueStart, valueEnd, varint } = readValue(buf, pos, end, wireType, number);
    pos = valueEnd;
    if (!field) {
      (obj[UNKNOWN] ??= []).push({ field: number, wireType, raw: Buffer.from(buf.subarray(fieldStart, valueEnd)) });
      continue;
    }
    const expected = wireTypeOf(field);
    if (field.packed && wireType === WireType.LEN && expected !== WireType.LEN) {
      const arr = (obj[field.name] ??= []);
      let p = valueStart;
      while (p < valueEnd) {
        const r = readValue(buf, p, valueEnd, expected, number);
        const v = convertScalar(schema, field, buf, r.valueStart, r.valueEnd, r.varint);
        if (v !== CLOSED_ENUM_UNKNOWN) arr.push(v);
        p = r.valueEnd;
      }
      continue;
    }
    if (wireType !== expected) {
      throw new ProtoDecodeError('wire_type_mismatch', `${message.fullName}.${field.name}: wire type ${wireType}, expected ${expected}`);
    }
    let value;
    if (field.kind === 'message') {
      value = decodeInner(schema, schema.message(field.typeName), buf, valueStart, valueEnd, depth + 1, opts);
    } else {
      value = convertScalar(schema, field, buf, valueStart, valueEnd, varint);
      if (value === CLOSED_ENUM_UNKNOWN) {
        (obj[UNKNOWN] ??= []).push({ field: number, wireType, raw: Buffer.from(buf.subarray(fieldStart, valueEnd)) });
        continue;
      }
    }
    if (field.repeated) {
      (obj[field.name] ??= []).push(value);
    } else if (field.kind === 'message' && obj[field.name] !== undefined) {
      mergeMessage(schema, schema.message(field.typeName), obj[field.name], value);
    } else {
      obj[field.name] = value;
    }
  }
  if (pos !== end) throw new ProtoDecodeError('truncated', 'field runs past the end of the message');
  if (!opts.partial) {
    for (const field of message.fields) {
      if (field.required && obj[field.name] === undefined) {
        throw new ProtoDecodeError('missing_required', `${message.fullName}.${field.name} is required`);
      }
    }
  }
  return obj;
}

function readValue(buf, pos, end, wireType, number) {
  switch (wireType) {
    case WireType.VARINT: {
      const v = decodeVarint(buf.subarray(0, end), pos);
      return { valueStart: pos, valueEnd: pos + v.length, varint: v.value };
    }
    case WireType.I64:
      if (pos + 8 > end) throw new ProtoDecodeError('truncated', `fixed64 field ${number} runs past the end`);
      return { valueStart: pos, valueEnd: pos + 8 };
    case WireType.I32:
      if (pos + 4 > end) throw new ProtoDecodeError('truncated', `fixed32 field ${number} runs past the end`);
      return { valueStart: pos, valueEnd: pos + 4 };
    case WireType.LEN: {
      const len = decodeVarint(buf.subarray(0, end), pos);
      const valueStart = pos + len.length;
      if (len.value > BigInt(end - valueStart)) {
        throw new ProtoDecodeError('truncated', `length-delimited field ${number} needs ${len.value} bytes, ${end - valueStart} left`);
      }
      return { valueStart, valueEnd: valueStart + Number(len.value) };
    }
    default:
      throw new ProtoDecodeError('invalid_wire_type', `wire type ${wireType}`);
  }
}

const CLOSED_ENUM_UNKNOWN = Symbol('closedEnumUnknown');

function convertScalar(schema, field, buf, start, end, varint) {
  const t = field.kind === 'enum' ? 'enum' : field.type;
  switch (t) {
    case 'int32': return Number(BigInt.asIntN(32, varint));
    case 'uint32': return Number(BigInt.asUintN(32, varint));
    case 'int64': return BigInt.asIntN(64, varint);
    case 'uint64': return varint;
    case 'sint32': return Number(BigInt.asIntN(32, zigzagDecode(BigInt.asUintN(32, varint))));
    case 'sint64': return BigInt.asIntN(64, zigzagDecode(varint));
    case 'bool': return varint !== 0n;
    case 'enum': {
      const n = Number(BigInt.asIntN(32, varint));
      const e = schema.enumType(field.typeName);
      if (e.byNumber.has(n)) return e.byNumber.get(n);
      // proto2 enums are closed: an unknown value is kept as an unknown field.
      return e.syntax === 'proto2' ? CLOSED_ENUM_UNKNOWN : n;
    }
    case 'fixed32': return buf.readUInt32LE(start);
    case 'sfixed32': return buf.readInt32LE(start);
    case 'fixed64': return buf.readBigUInt64LE(start);
    case 'sfixed64': return buf.readBigInt64LE(start);
    case 'float': return buf.readFloatLE(start);
    case 'double': return buf.readDoubleLE(start);
    case 'string':
      try {
        return utf8.decode(buf.subarray(start, end));
      } catch {
        throw new ProtoDecodeError('invalid_utf8', `${field.name} is not valid UTF-8`);
      }
    case 'bytes': return Buffer.from(buf.subarray(start, end));
    default: throw new Error(`cannot decode ${t}`);
  }
}

function mergeMessage(schema, message, target, source) {
  for (const field of message.fields) {
    const v = source[field.name];
    if (v === undefined) continue;
    if (field.repeated) target[field.name] = [...(target[field.name] ?? []), ...v];
    else if (field.kind === 'message' && target[field.name] !== undefined) {
      mergeMessage(schema, schema.message(field.typeName), target[field.name], v);
    } else target[field.name] = v;
  }
  if (source[UNKNOWN]) target[UNKNOWN] = [...(target[UNKNOWN] ?? []), ...source[UNKNOWN]];
}

// ---------------------------------------------------------------- JSON view

/**
 * JSON-friendly view of a decoded message, as used in the fixtures: proto field names, enum names,
 * bytes as base64, 64-bit integers as strings (protobuf JSON mapping with preserved field names).
 * Unknown fields are not part of the view; see unknownFieldsView().
 */
export function toJsonView(value) {
  if (Buffer.isBuffer(value)) return value.toString('base64');
  if (typeof value === 'bigint') return value.toString();
  if (Array.isArray(value)) return value.map(toJsonView);
  if (value && typeof value === 'object') {
    const out = {};
    for (const [k, v] of Object.entries(value)) out[k] = toJsonView(v);
    return out;
  }
  return value;
}

/** Inverse of toJsonView for a given message type (base64 -> Buffer, numeric strings -> bigint). */
export function fromJsonView(schema, typeName, json) {
  const message = schema.message(typeName);
  const out = {};
  for (const [k, v] of Object.entries(json ?? {})) {
    const field = message.byName.get(k);
    if (!field) throw new Error(`${typeName} has no field ${k}`);
    const conv = (x) => {
      if (field.kind === 'message') return fromJsonView(schema, field.typeName, x);
      if (field.type === 'bytes') return Buffer.from(x, 'base64');
      if (['int64', 'uint64', 'sint64', 'fixed64', 'sfixed64'].includes(field.type)) return BigInt(x);
      return x;
    };
    out[k] = field.repeated ? v.map(conv) : conv(v);
  }
  return out;
}

/** Lists unknown fields of a decoded message tree as [{ path, field, wire_type, raw_hex }]. */
export function unknownFieldsView(value, path = '') {
  const out = [];
  if (!value || typeof value !== 'object' || Buffer.isBuffer(value)) return out;
  for (const u of value[UNKNOWN] ?? []) out.push({ path: path || '.', field: u.field, wire_type: u.wireType, raw_hex: u.raw.toString('hex') });
  for (const [k, v] of Object.entries(value)) {
    if (Array.isArray(v)) v.forEach((item, i) => out.push(...unknownFieldsView(item, `${path}.${k}[${i}]`)));
    else if (v && typeof v === 'object' && !Buffer.isBuffer(v)) out.push(...unknownFieldsView(v, `${path}.${k}`));
  }
  return out;
}
