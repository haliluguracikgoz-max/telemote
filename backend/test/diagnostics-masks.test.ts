import { describe, expect, it } from 'vitest';

import { maskEmails, maskTokens, sanitizeDiagnosticPayload } from '../src/services/telemetry';

// The regexes the scanners replace: the same matches, but they backtrack quadratically on long
// runs (minutes for a 1 MiB string on Node 22), so one payload could stall the API.
const EMAIL_REGEX = /[^\s@"'<>()[\]]+@[^\s@"'<>()[\]]+\.[^\s@"'<>()[\]]+/g;
const TOKEN_REGEX = /\beyJ[\w-]+\.[\w-]+\.[\w-]+/g;

function maskWith(pattern: RegExp, label: string, text: string) {
  let count = 0;
  const masked = text.replace(pattern, () => {
    count += 1;
    return label;
  });
  return { text: masked, count };
}

/** Seeded pseudo-random texts (mulberry32), so a failure replays the same way. */
function randomTexts(alphabet: readonly string[], count: number, seed: number): string[] {
  let state = seed >>> 0;
  const next = (): number => {
    state = (state + 0x6d2b79f5) >>> 0;
    let t = state;
    t = Math.imul(t ^ (t >>> 15), t | 1);
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
    return ((t ^ (t >>> 14)) >>> 0) / 4_294_967_296;
  };
  return Array.from({ length: count }, () => {
    const length = Math.floor(next() * 40);
    let text = '';
    for (let i = 0; i < length; i++) text += alphabet[Math.floor(next() * alphabet.length)];
    return text;
  });
}

describe('diagnostics text masks', () => {
  it('find the same email addresses as the regex they replace', () => {
    const alphabet = ['a', 'b', '7', '.', '.', '@', '@', ' ', ' ', '\n', '-', '+', ','];
    alphabet.push('"', "'", '<', '>', '(', ')', '[', ']', ':', 'é');
    for (const text of randomTexts(alphabet, 10_000, 1)) {
      const expected = maskWith(EMAIL_REGEX, '[email]', text);
      expect(maskEmails(text), JSON.stringify(text)).toEqual(expected);
    }
    expect(maskEmails('to a@b.co and (c@d.e) not @x.y, f@g or h@.i')).toEqual({
      text: 'to [email] and ([email]) not @x.y, f@g or h@.i',
      count: 2,
    });
  });

  it('find the same tokens as the regex they replace', () => {
    const alphabet = ['eyJ', 'eyJ', 'e', 'y', 'J', 'a', '9', '_', '-', '.', '.', ' ', '/', ':', 'é'];
    for (const text of randomTexts(alphabet, 10_000, 2)) {
      const expected = maskWith(TOKEN_REGEX, '[token]', text);
      expect(maskTokens(text), JSON.stringify(text)).toEqual(expected);
    }
    expect(maskTokens('Bearer eyJa.b.c-d, xeyJa.b.c, eyJa.b, eyJ.a.b')).toEqual({
      text: 'Bearer [token], xeyJa.b.c, eyJa.b, eyJ.a.b',
      count: 1,
    });
  });

  it('take linear time on hostile text', () => {
    // 256 KiB each: a few milliseconds when every mask is linear, seconds for a quadratic one.
    const size = 256 * 1024;
    const hostile: Record<string, string> = {
      'one character': 'x'.repeat(size),
      'at signs': 'a@'.repeat(size / 2),
      'long run after an at sign': `a@${'b'.repeat(size)}`,
      'dotted digits': '1.'.repeat(size / 2),
      colons: 'a:'.repeat(size / 2),
      'hex digits': 'f'.repeat(size),
      'token starts': 'eyJ-'.repeat(size / 4),
      'token segments': 'eyJa.'.repeat(Math.floor(size / 5)),
      spaces: ' '.repeat(size),
      mixed: ' eyJ@1.a:'.repeat(Math.floor(size / 9)),
    };
    for (const [name, text] of Object.entries(hostile)) {
      const started = performance.now();
      sanitizeDiagnosticPayload({ text });
      expect(performance.now() - started, name).toBeLessThan(500);
    }
  });
});
