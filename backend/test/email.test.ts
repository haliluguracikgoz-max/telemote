import { describe, expect, it } from 'vitest';

import { DisabledMailer, ResendMailer, type ResendEmailsClient } from '../src/email/mailer';
import { COPY, expirySentence, LOCALES, renderLoginCodeEmail } from '../src/email/templates';

const render = (locale: (typeof LOCALES)[number], appName = 'Telemote') =>
  renderLoginCodeEmail({ appName, code: '042917', locale, expiresInMinutes: 10 });

/** Every user-visible string of a locale, rendered with sample values. */
function allStrings(locale: (typeof LOCALES)[number]): string[] {
  const c = COPY[locale];
  return [
    c.subject('Telemote', '042917'),
    c.heading,
    c.intro('Telemote'),
    c.ignore,
    c.noShare,
    c.footer('Telemote'),
    ...[0, 1, 2, 3, 10, 11, 100].map((n) => expirySentence(locale, n)),
  ];
}

describe('login code email', () => {
  it.each(LOCALES)('%s: subject, text and HTML carry the code, the app name and the expiry', (locale) => {
    const email = render(locale);
    expect(email.subject).toContain('042917');
    expect(email.subject).toContain('Telemote');
    expect(email.text).toContain('042917');
    expect(email.text).toContain(expirySentence(locale, 10));
    expect(email.html).toContain('042917');
    expect(email.html).toContain(`lang="${locale}"`);
    expect(email.html).toContain(`dir="${locale === 'ar' ? 'rtl' : 'ltr'}"`);
    // The code is always shown left-to-right.
    expect(email.html).toMatch(/<div dir="ltr"[^>]*>042917<\/div>/);
  });

  it('localized copy per language (spot checks)', () => {
    expect(render('en').subject).toBe('042917 is your Telemote sign-in code');
    expect(render('fr').subject).toBe('042917 est votre code de connexion à Telemote');
    expect(render('es').subject).toBe('042917 es tu código para iniciar sesión en Telemote');
    expect(render('tr').subject).toBe('Telemote giriş kodunuz: 042917');
    expect(render('ar').subject).toBe('رمز تسجيل الدخول إلى Telemote هو 042917');
    expect(expirySentence('en', 10)).toBe('This code expires in 10 minutes.');
    expect(expirySentence('tr', 10)).toBe('Bu kod 10 dakika boyunca geçerlidir.');
    expect(expirySentence('es', 10)).toBe('Este código expira en 10 minutos.');
    expect(expirySentence('fr', 10)).toBe('Ce code expire dans 10 minutes.');
  });

  it('Arabic uses every CLDR plural category correctly', () => {
    expect(expirySentence('ar', 0)).toContain('0 دقيقة');
    expect(expirySentence('ar', 1)).toContain('دقيقة واحدة');
    expect(expirySentence('ar', 2)).toContain('دقيقتين');
    expect(expirySentence('ar', 10)).toContain('10 دقائق');
    expect(expirySentence('ar', 11)).toContain('11 دقيقة');
    expect(expirySentence('ar', 100)).toContain('100 دقيقة');
    expect(expirySentence('en', 1)).toBe('This code expires in 1 minute.');
    expect(expirySentence('fr', 1)).toBe('Ce code expire dans 1 minute.');
    expect(expirySentence('es', 1)).toBe('Este código expira en 1 minuto.');
  });

  it('French typography: U+00A0 before ":", U+202F before "!", "?", ";"', () => {
    for (const text of allStrings('fr')) {
      expect(text).not.toMatch(/[^ ]:/);
      expect(text).not.toMatch(/[^ ][!?;]/);
      expect(text).not.toMatch(/ [:!?;]/);
      // Typographic apostrophes only.
      expect(text).not.toContain("'");
    }
  });

  it('no language keeps ASCII placeholders or English leftovers', () => {
    for (const locale of LOCALES) {
      for (const text of allStrings(locale)) {
        expect(text).not.toMatch(/\{\w+\}/);
        expect(text).not.toContain('undefined');
      }
    }
    for (const locale of ['ar', 'tr', 'fr', 'es'] as const) {
      expect(COPY[locale].ignore).not.toBe(COPY.en.ignore);
    }
  });

  it('escapes the app name in HTML and isolates it for RTL', () => {
    const email = render('ar', 'Tele<b>"mote"</b>');
    expect(email.html).not.toContain('<b>');
    expect(email.html).toContain('<bdi>Tele&#60;b&#62;&#34;mote&#34;&#60;/b&#62;</bdi>');
  });

  it('plain text has no HTML', () => {
    for (const locale of LOCALES) expect(render(locale).text).not.toMatch(/<[a-z]/i);
  });
});

describe('ResendMailer', () => {
  it('sends text + HTML from RESEND_FROM with an idempotency key per code', async () => {
    const calls: unknown[] = [];
    const client: ResendEmailsClient = {
      emails: {
        send: async (payload, options) => {
          calls.push({ payload, options });
          return { error: null };
        },
      },
    };
    const mailer = new ResendMailer(client, 'Telemote <onboarding@resend.dev>', 'Telemote');
    await mailer.sendLoginCode({
      to: 'a@example.com',
      code: '123456',
      locale: 'es',
      expiresInMinutes: 10,
      idempotencyKey: 'code-1',
    });
    expect(calls).toEqual([
      {
        payload: expect.objectContaining({
          from: 'Telemote <onboarding@resend.dev>',
          to: ['a@example.com'],
          subject: '123456 es tu código para iniciar sesión en Telemote',
          text: expect.stringContaining('123456'),
          html: expect.stringContaining('lang="es"'),
        }),
        options: { idempotencyKey: 'login-code/code-1' },
      },
    ]);
  });

  it('throws a redacted error when Resend refuses', async () => {
    const client: ResendEmailsClient = {
      emails: {
        send: async () => ({
          error: {
            name: 'validation_error',
            message: 'You can only send testing emails to your own email address (owner@example.com).',
          },
        }),
      },
    };
    const mailer = new ResendMailer(client, 'x <a@b.c>', 'Telemote');
    const error = await mailer
      .sendLoginCode({ to: 'a@example.com', code: '123456', locale: 'en', expiresInMinutes: 10, idempotencyKey: 'k' })
      .catch((e: Error) => e);
    expect(error).toBeInstanceOf(Error);
    expect((error as Error).message).toContain('validation_error');
    expect((error as Error).message).not.toContain('owner@example.com');
  });

  it('DisabledMailer reports disabled and refuses to send', async () => {
    const mailer = new DisabledMailer();
    expect(mailer.enabled).toBe(false);
    await expect(mailer.sendLoginCode()).rejects.toThrow('RESEND_API_KEY');
  });
});
