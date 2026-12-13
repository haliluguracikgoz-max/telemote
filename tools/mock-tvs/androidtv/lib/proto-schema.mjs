// Minimal .proto parser: enough of the protobuf language (proto2 and proto3) for
// shared/proto/androidtv/*.proto. It reads messages, nested messages, enums, fields with labels and
// [default = ...], and ignores options. No imports, groups, extensions, maps or services.
import { readFileSync } from 'node:fs';

const SCALAR_TYPES = new Set([
  'double', 'float', 'int32', 'int64', 'uint32', 'uint64', 'sint32', 'sint64',
  'fixed32', 'fixed64', 'sfixed32', 'sfixed64', 'bool', 'string', 'bytes',
]);

export class ProtoSyntaxError extends Error {}

function tokenize(text, file) {
  const tokens = [];
  let i = 0;
  let line = 1;
  while (i < text.length) {
    const c = text[i];
    if (c === '\n') { line++; i++; continue; }
    if (c === ' ' || c === '\t' || c === '\r') { i++; continue; }
    if (c === '/' && text[i + 1] === '/') {
      while (i < text.length && text[i] !== '\n') i++;
      continue;
    }
    if (c === '/' && text[i + 1] === '*') {
      const end = text.indexOf('*/', i + 2);
      if (end < 0) throw new ProtoSyntaxError(`${file}:${line}: unterminated comment`);
      for (let j = i; j < end; j++) if (text[j] === '\n') line++;
      i = end + 2;
      continue;
    }
    if (c === '"' || c === "'") {
      let j = i + 1;
      let value = '';
      while (j < text.length && text[j] !== c) {
        if (text[j] === '\\') { value += text[j + 1]; j += 2; continue; }
        if (text[j] === '\n') throw new ProtoSyntaxError(`${file}:${line}: newline in string`);
        value += text[j++];
      }
      if (j >= text.length) throw new ProtoSyntaxError(`${file}:${line}: unterminated string`);
      tokens.push({ kind: 'string', value, line });
      i = j + 1;
      continue;
    }
    const word = /^[A-Za-z_][A-Za-z0-9_.]*|^-?[0-9][A-Za-z0-9_.+-]*/.exec(text.slice(i, i + 256));
    if (word) {
      tokens.push({ kind: /^-?[0-9]/.test(word[0]) ? 'number' : 'ident', value: word[0], line });
      i += word[0].length;
      continue;
    }
    if ('{}[]()=;,<>'.includes(c)) { tokens.push({ kind: 'symbol', value: c, line }); i++; continue; }
    throw new ProtoSyntaxError(`${file}:${line}: unexpected character ${JSON.stringify(c)}`);
  }
  return tokens;
}

function parseInteger(text, where) {
  const negative = text.startsWith('-');
  const body = negative ? text.slice(1) : text;
  let value;
  if (/^0x[0-9a-f]+$/i.test(body)) value = parseInt(body.slice(2), 16);
  else if (/^0[0-7]*$/.test(body)) value = parseInt(body, 8);
  else if (/^[1-9][0-9]*$/.test(body)) value = parseInt(body, 10);
  else throw new ProtoSyntaxError(`${where}: invalid integer ${text}`);
  if (!Number.isSafeInteger(value)) throw new ProtoSyntaxError(`${where}: integer out of range ${text}`);
  return negative ? -value : value;
}

/**
 * Parses one .proto file into raw declarations.
 * @returns {{syntax: string, package: string, messages: object[], enums: object[]}}
 */
export function parseProtoText(text, file = '<proto>') {
  const tokens = tokenize(text, file);
  let pos = 0;
  const peek = () => tokens[pos];
  const where = () => `${file}:${tokens[Math.min(pos, tokens.length - 1)]?.line ?? 0}`;
  const next = () => {
    if (pos >= tokens.length) throw new ProtoSyntaxError(`${file}: unexpected end of file`);
    return tokens[pos++];
  };
  const expect = (value) => {
    const t = next();
    if (t.value !== value) throw new ProtoSyntaxError(`${file}:${t.line}: expected ${value}, got ${t.value}`);
    return t;
  };
  const expectIdent = () => {
    const t = next();
    if (t.kind !== 'ident') throw new ProtoSyntaxError(`${file}:${t.line}: expected identifier, got ${t.value}`);
    return t.value;
  };
  const skipStatement = () => {
    let depth = 0;
    for (;;) {
      const t = next();
      if (t.value === '{' || t.value === '[' || t.value === '(') depth++;
      else if (t.value === '}' || t.value === ']' || t.value === ')') depth--;
      else if (t.value === ';' && depth === 0) return;
    }
  };

  const result = { syntax: 'proto2', package: '', messages: [], enums: [] };

  function parseFieldOptions() {
    const options = {};
    if (peek()?.value !== '[') return options;
    next();
    for (;;) {
      const nameTok = next();
      let name = nameTok.value;
      if (name === '(') { name = `(${expectIdent()})`; expect(')'); }
      expect('=');
      const valueTok = next();
      options[name] = valueTok;
      const sep = next();
      if (sep.value === ']') break;
      if (sep.value !== ',') throw new ProtoSyntaxError(`${file}:${sep.line}: expected , or ]`);
    }
    return options;
  }

  function parseEnum() {
    const name = expectIdent();
    expect('{');
    const values = [];
    while (peek()?.value !== '}') {
      const t = peek();
      if (t.value === 'option' || t.value === 'reserved') { skipStatement(); continue; }
      if (t.value === ';') { next(); continue; }
      const valueName = expectIdent();
      expect('=');
      const number = parseInteger(next().value, where());
      parseFieldOptions();
      expect(';');
      values.push({ name: valueName, number });
    }
    expect('}');
    return { name, values };
  }

  function parseMessage() {
    const name = expectIdent();
    expect('{');
    const message = { name, fields: [], messages: [], enums: [] };
    while (peek()?.value !== '}') {
      const t = peek();
      if (t.value === ';') { next(); continue; }
      if (t.value === 'message') { next(); message.messages.push(parseMessage()); continue; }
      if (t.value === 'enum') { next(); message.enums.push(parseEnum()); continue; }
      if (t.value === 'option' || t.value === 'reserved' || t.value === 'extensions') { skipStatement(); continue; }
      if (t.value === 'oneof' || t.value === 'map' || t.value === 'group' || t.value === 'extend') {
        throw new ProtoSyntaxError(`${file}:${t.line}: '${t.value}' is not supported by this parser`);
      }
      let label = 'singular';
      if (t.value === 'optional' || t.value === 'required' || t.value === 'repeated') { label = t.value; next(); }
      const type = expectIdent();
      const fieldName = expectIdent();
      expect('=');
      const number = parseInteger(next().value, where());
      const options = parseFieldOptions();
      expect(';');
      if (number < 1 || number > 536870911 || (number >= 19000 && number <= 19999)) {
        throw new ProtoSyntaxError(`${where()}: invalid field number ${number}`);
      }
      message.fields.push({ name: fieldName, number, type, label, options });
    }
    expect('}');
    return message;
  }

  while (pos < tokens.length) {
    const t = next();
    if (t.value === 'syntax') {
      expect('=');
      result.syntax = next().value;
      expect(';');
    } else if (t.value === 'package') {
      result.package = expectIdent();
      expect(';');
    } else if (t.value === 'option') {
      pos--; skipStatement();
    } else if (t.value === 'import') {
      throw new ProtoSyntaxError(`${file}:${t.line}: imports are not supported`);
    } else if (t.value === 'message') {
      result.messages.push(parseMessage());
    } else if (t.value === 'enum') {
      result.enums.push(parseEnum());
    } else if (t.value === ';') {
      // empty statement
    } else {
      throw new ProtoSyntaxError(`${file}:${t.line}: unexpected ${t.value}`);
    }
  }
  if (result.syntax !== 'proto2' && result.syntax !== 'proto3') {
    throw new ProtoSyntaxError(`${file}: unsupported syntax ${result.syntax}`);
  }
  return result;
}

/**
 * A set of parsed .proto files with resolved type references.
 * Message and enum names are fully qualified ("remote.RemoteMessage").
 */
export class ProtoSchema {
  constructor() {
    this.messages = new Map();
    this.enums = new Map();
  }

  /** Adds a parsed file. Call resolve() after the last file. */
  addFile(parsed) {
    const prefix = parsed.package ? `${parsed.package}.` : '';
    const addEnum = (e, scope) => {
      const fullName = `${scope}${e.name}`;
      const values = new Map();
      const byNumber = new Map();
      for (const v of e.values) {
        values.set(v.name, v.number);
        if (!byNumber.has(v.number)) byNumber.set(v.number, v.name);
      }
      if (this.enums.has(fullName)) throw new ProtoSyntaxError(`duplicate enum ${fullName}`);
      this.enums.set(fullName, { name: e.name, fullName, values, byNumber, syntax: parsed.syntax,
        firstValue: e.values[0]?.number ?? 0 });
    };
    const addMessage = (m, scope) => {
      const fullName = `${scope}${m.name}`;
      if (this.messages.has(fullName)) throw new ProtoSyntaxError(`duplicate message ${fullName}`);
      this.messages.set(fullName, { name: m.name, fullName, syntax: parsed.syntax, rawFields: m.fields,
        scope: fullName, fields: [], byNumber: new Map(), byName: new Map() });
      for (const e of m.enums) addEnum(e, `${fullName}.`);
      for (const nested of m.messages) addMessage(nested, `${fullName}.`);
    };
    for (const e of parsed.enums) addEnum(e, prefix);
    for (const m of parsed.messages) addMessage(m, prefix);
    return this;
  }

  /** Resolves every field type. */
  resolve() {
    for (const message of this.messages.values()) {
      message.fields = [];
      message.byNumber.clear();
      message.byName.clear();
      for (const raw of message.rawFields) {
        const field = { name: raw.name, number: raw.number, label: raw.label, type: raw.type, kind: 'scalar', typeName: raw.type };
        if (!SCALAR_TYPES.has(raw.type)) {
          const resolved = this.#lookup(raw.type, message.scope);
          if (!resolved) throw new ProtoSyntaxError(`${message.fullName}.${raw.name}: unknown type ${raw.type}`);
          field.kind = resolved.kind;
          field.typeName = resolved.fullName;
        }
        if (raw.label === 'repeated') field.repeated = true;
        if (raw.label === 'required') field.required = true;
        // proto3 singular scalars have implicit presence; everything else has explicit presence.
        field.implicitPresence = message.syntax === 'proto3' && raw.label === 'singular' && field.kind !== 'message';
        field.packed = field.repeated && field.kind !== 'message' && field.type !== 'string' && field.type !== 'bytes' &&
          (raw.options.packed ? raw.options.packed.value === 'true' : message.syntax === 'proto3');
        if (raw.options.default) field.defaultToken = raw.options.default.value;
        if (message.byNumber.has(field.number)) throw new ProtoSyntaxError(`${message.fullName}: duplicate field number ${field.number}`);
        message.fields.push(field);
        message.byNumber.set(field.number, field);
        message.byName.set(field.name, field);
      }
      message.fields.sort((a, b) => a.number - b.number);
    }
    return this;
  }

  #lookup(typeName, scope) {
    if (typeName.startsWith('.')) return this.#find(typeName.slice(1));
    const parts = scope.split('.');
    for (let i = parts.length; i >= 0; i--) {
      const candidate = [...parts.slice(0, i), typeName].join('.');
      const found = this.#find(candidate);
      if (found) return found;
    }
    return null;
  }

  #find(fullName) {
    if (this.messages.has(fullName)) return { kind: 'message', fullName };
    if (this.enums.has(fullName)) return { kind: 'enum', fullName };
    return null;
  }

  message(fullName) {
    const m = this.messages.get(fullName);
    if (!m) throw new Error(`unknown message type ${fullName}`);
    return m;
  }

  enumType(fullName) {
    const e = this.enums.get(fullName);
    if (!e) throw new Error(`unknown enum type ${fullName}`);
    return e;
  }
}

/** Parses and resolves .proto files. */
export function loadProtoFiles(files) {
  const schema = new ProtoSchema();
  for (const file of files) schema.addFile(parseProtoText(readFileSync(file, 'utf8'), file));
  return schema.resolve();
}
