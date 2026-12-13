// Minimal, safe HTML building: `html` escapes every interpolated value unless it is already
// trusted markup (a `Raw`, made by `raw()` or by another `html` template).

export class Raw {
  constructor(value) {
    this.value = String(value);
  }

  toString() {
    return this.value;
  }
}

export const raw = (value) => (value instanceof Raw ? value : new Raw(value));

const ESCAPES = { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' };

export function esc(value) {
  return String(value).replace(/[&<>"']/g, (c) => ESCAPES[c]);
}

function renderValue(value) {
  if (value === null || value === undefined || value === false || value === true) return '';
  if (value instanceof Raw) return value.value;
  if (Array.isArray(value)) return value.map(renderValue).join('');
  return esc(value);
}

export function html(strings, ...values) {
  let out = strings[0];
  for (let i = 0; i < values.length; i++) out += renderValue(values[i]) + strings[i + 1];
  return new Raw(out);
}

/** Attributes from an object: `true` writes a bare attribute, null/false/undefined is skipped. */
export function attrs(object) {
  return raw(
    Object.entries(object)
      .filter(([, v]) => v !== null && v !== undefined && v !== false)
      .map(([k, v]) => (v === true ? ` ${k}` : ` ${k}="${esc(v)}"`))
      .join(''),
  );
}

/** Joins class names, skipping empty ones. */
export const cx = (...names) => names.filter(Boolean).join(' ');
