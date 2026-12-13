// Unit tests of the build helpers: escaping, the content markup, JSON-LD serialization, CSS
// minification, the PNG reader and writer, and the color contrast of the theme.

import assert from 'node:assert/strict';
import { describe, test } from 'node:test';

import { SECURITY_TXT_WARN_DAYS, fileForPath, minifyCss, redirectRules, securityTxtWarning } from '../build/build.mjs';
import { esc, html, raw } from '../build/lib/html.mjs';
import { context, inline, plain, withValues } from '../build/lib/i18n.mjs';
import { decodePng, encodePng, visibleBox } from '../build/lib/png.mjs';
import { jsonLd } from '../build/lib/seo.mjs';
import { contrast, contrastPairs, theme } from '../build/theme.mjs';
import { site } from '../site.config.mjs';

const LS = String.fromCharCode(0x2028);
const fakeContent = { meta: { price: 'US$3.99' } };

describe('html', () => {
  test('escapes interpolated values and keeps trusted markup', () => {
    assert.equal(esc(`<a href="x">'&'</a>`), '&lt;a href=&quot;x&quot;&gt;&#39;&amp;&#39;&lt;/a&gt;');
    const name = '<script>alert(1)</script>';
    assert.equal(String(html`<p>${name}</p>`), '<p>&lt;script&gt;alert(1)&lt;/script&gt;</p>');
    assert.equal(String(html`<p>${raw('<b>ok</b>')}</p>`), '<p><b>ok</b></p>');
    assert.equal(String(html`<p>${[html`<i>a</i>`, 'b<']}</p>`), '<p><i>a</i>b&lt;</p>');
    assert.equal(String(html`${null}${undefined}${false}${true}`), '');
  });
});

describe('content markup', () => {
  const en = context('en', fakeContent);
  const fr = context('fr', fakeContent);

  test('renders bold, links and placeholders, and escapes everything else', () => {
    assert.equal(String(inline('Tap **Delete Account** <now>', en)), 'Tap <strong>Delete Account</strong> &lt;now&gt;');
    assert.equal(String(inline('See [our policy](page:privacy#rights).', fr)), 'See <a href="/fr/privacy/#rights">our policy</a>.');
    assert.equal(String(inline('[Top](#top)', en)), '<a href="#top">Top</a>');
    assert.equal(
      String(inline('Go to [Apple](https://www.apple.com/a?b=1&c=2).', en)),
      'Go to <a href="https://www.apple.com/a?b=1&amp;c=2" rel="noopener">Apple</a>.',
    );
    assert.equal(
      String(inline('Write to {email}.', en)),
      `Write to <a href="mailto:${site.supportEmail}">${site.supportEmail}</a>.`,
    );
    assert.equal(String(inline('{hours} hours, then {price}', en)), '24 hours, then US$3.99');
  });

  test('rejects unknown placeholders and link targets', () => {
    assert.throws(() => inline('Hello {nobody}', en), /Unknown placeholder/);
    assert.throws(() => inline('[x](javascript:alert(1))', en), /Unsupported link target/);
    assert.throws(() => inline('[x](http://example.com)', en), /Unsupported link target/);
    assert.throws(() => inline('[x](page:nowhere)', en), /Unknown page/);
  });

  test('keeps short hyphenated words on one line, and only in text', () => {
    assert.equal(
      String(inline('Your Wi-Fi, an e-mail, a 6-digit code, peut-il, a third-party app', en)),
      'Your <span class="nobr">Wi-Fi</span>, an <span class="nobr">e-mail</span>, a <span class="nobr">6-digit</span> code, ' +
        '<span class="nobr">peut-il</span>, a third-party app',
    );
    assert.equal(
      String(inline('See [who we are](page:privacy#who-we-are) on **Wi-Fi**', en)),
      'See <a href="/privacy/#who-we-are">who we are</a> on <strong><span class="nobr">Wi-Fi</span></strong>',
    );
    assert.equal(plain('Your Wi-Fi', en), 'Your Wi-Fi');
  });

  test('plain text drops the markup', () => {
    assert.equal(plain('Tap **Delete** in [Settings](page:support), {appName}', en), 'Tap Delete in Settings, Telemote');
    assert.equal(plain('Effective {date}', withValues(en, { date: '1 May 2027' })), 'Effective 1 May 2027');
  });
});

describe('JSON-LD', () => {
  test('cannot close its script element and stays valid JSON', () => {
    const text = jsonLd([{ name: `</script><script>alert(1)</script>${LS}x` }]);
    assert.ok(!text.includes('<'));
    assert.ok(!text.includes(LS));
    assert.equal(JSON.parse(text)['@graph'][0].name, `</script><script>alert(1)</script>${LS}x`);
  });
});

describe('build helpers', () => {
  test('minifies CSS without changing tokens', () => {
    // Spaces around `:` stay: in a selector a space before `:` changes its meaning.
    assert.equal(minifyCss('/* c */ a > b ,  c {\n  color: red ;\n}\n'), 'a>b,c{color: red}');
    assert.equal(minifyCss('@media (min-width: 40em) { .x { margin: 0 auto; } }'), '@media (min-width: 40em){.x{margin: 0 auto}}');
    assert.equal(minifyCss('.a :hover{}'), '.a :hover{}');
  });

  test('maps clean URLs to files', () => {
    assert.equal(fileForPath('/'), 'index.html');
    assert.equal(fileForPath('/fr/support/'), 'fr/support/index.html');
  });

  test('redirects never point at themselves', () => {
    for (const [from, to] of redirectRules()) assert.notEqual(from, to);
  });

  test('warns about security.txt from 60 days before it expires', () => {
    const expires = '2027-12-01T00:00:00.000Z';
    const at = (days) => Date.parse(expires) - days * 86_400_000;
    assert.equal(SECURITY_TXT_WARN_DAYS, 60);
    assert.equal(securityTxtWarning(expires, at(61)), null);
    assert.equal(securityTxtWarning(expires, at(60.5)), null);
    assert.match(securityTxtWarning(expires, at(60)), /^security\.txt expires in 60 days, on 2027-12-01: /);
    assert.match(securityTxtWarning(expires, at(0.5)), /^security\.txt expires in 1 day, on 2027-12-01: /);
    assert.match(securityTxtWarning(expires, at(0)), /^security\.txt expired on 2027-12-01: /);
    assert.match(securityTxtWarning(expires, at(-30)), /^security\.txt expired on 2027-12-01: .*site\.securityTxtExpires/);
  });

  test('takes the copyright year from the build date', () => {
    assert.equal(site.copyrightYear, new Date().getUTCFullYear());
  });
});

describe('PNG', () => {
  test('round-trips RGBA pixels and finds the visible box', () => {
    const width = 7;
    const height = 5;
    const rgba = new Uint8Array(width * height * 4);
    for (let y = 1; y <= 3; y++) {
      for (let x = 2; x <= 5; x++) {
        const i = (y * width + x) * 4;
        rgba.set([x * 30, y * 50, 200, 255], i);
      }
    }
    const bytes = encodePng(width, height, rgba);
    const image = decodePng(bytes);
    assert.equal(image.width, width);
    assert.equal(image.height, height);
    assert.deepEqual([...image.rgba()], [...rgba]);
    assert.deepEqual(visibleBox(bytes), { x: 2, y: 1, width: 4, height: 3 });
  });

  test('rejects data that is not a PNG', () => {
    assert.throws(() => decodePng(Buffer.from('not a png at all')));
  });
});

describe('theme', () => {
  for (const mode of ['light', 'dark']) {
    test(`${mode} colors meet WCAG 2.2 AA contrast`, () => {
      for (const [fg, bg, minimum] of contrastPairs) {
        const ratio = contrast(theme[mode][fg], theme[mode][bg]);
        assert.ok(ratio >= minimum, `${fg} on ${bg}: ${ratio.toFixed(2)} < ${minimum}`);
      }
    });
  }
});
