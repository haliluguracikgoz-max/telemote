/**
 * Localized sign-in code email (en, fr, es, tr, ar), plain text + HTML.
 *
 * Copy rules (CLAUDE.md, Localization): native-level text, the app name is always a parameter,
 * numbers go through full CLDR plural rules, French puts U+00A0 before ":" (and U+202F before
 * "!", "?", ";"), Arabic is Modern Standard Arabic and its HTML is RTL. The code itself is always
 * rendered left-to-right in ASCII digits so it can be typed or auto-filled.
 */

export const LOCALES = ['en', 'fr', 'es', 'tr', 'ar'] as const;
export type Locale = (typeof LOCALES)[number];

export function isLocale(value: string): value is Locale {
  return (LOCALES as readonly string[]).includes(value);
}

type PluralForms = Partial<Record<Intl.LDMLPluralRule, (n: number) => string>> & {
  other: (n: number) => string;
};

interface Copy {
  subject: (app: string, code: string) => string;
  heading: string;
  intro: (app: string) => string;
  expiry: PluralForms;
  ignore: string;
  noShare: string;
  footer: (app: string) => string;
}

const NBSP = ' ';

export const COPY: Record<Locale, Copy> = {
  en: {
    subject: (app, code) => `${code} is your ${app} sign-in code`,
    heading: 'Your sign-in code',
    intro: (app) => `Enter this code in ${app} to sign in:`,
    expiry: {
      one: () => 'This code expires in 1 minute.',
      other: (n) => `This code expires in ${n} minutes.`,
    },
    ignore:
      'If you didn’t request this code, you can ignore this email. Someone may have typed your email address by mistake.',
    noShare: 'For your security, don’t share this code with anyone.',
    footer: (app) => `This is an automated message from ${app}.`,
  },
  fr: {
    subject: (app, code) => `${code} est votre code de connexion à ${app}`,
    heading: 'Votre code de connexion',
    intro: (app) => `Saisissez ce code dans ${app} pour vous connecter${NBSP}:`,
    expiry: {
      one: (n) => `Ce code expire dans ${n}${NBSP}minute.`,
      other: (n) => `Ce code expire dans ${n}${NBSP}minutes.`,
    },
    ignore: `Si vous n’avez pas demandé ce code, vous pouvez ignorer cet e-mail${NBSP}: quelqu’un a peut-être saisi votre adresse par erreur.`,
    noShare: 'Pour votre sécurité, ne communiquez ce code à personne.',
    footer: (app) => `Ce message automatique vous a été envoyé par ${app}.`,
  },
  es: {
    subject: (app, code) => `${code} es tu código para iniciar sesión en ${app}`,
    heading: 'Tu código para iniciar sesión',
    intro: (app) => `Escribe este código en ${app} para iniciar sesión:`,
    expiry: {
      one: () => 'Este código expira en 1 minuto.',
      other: (n) => `Este código expira en ${n} minutos.`,
    },
    ignore:
      'Si no solicitaste este código, puedes ignorar este correo. Es posible que alguien haya escrito tu dirección por error.',
    noShare: 'Por tu seguridad, no compartas este código con nadie.',
    footer: (app) => `Este es un mensaje automático de ${app}.`,
  },
  tr: {
    subject: (app, code) => `${app} giriş kodunuz: ${code}`,
    heading: 'Giriş kodunuz',
    intro: (app) => `Giriş yapmak için bu kodu ${app} uygulamasına girin:`,
    expiry: {
      other: (n) => `Bu kod ${n} dakika boyunca geçerlidir.`,
    },
    ignore:
      'Bu kodu siz istemediyseniz bu e-postayı yok sayabilirsiniz. Birisi e-posta adresinizi yanlışlıkla yazmış olabilir.',
    noShare: 'Güvenliğiniz için bu kodu kimseyle paylaşmayın.',
    footer: (app) => `Bu, ${app} tarafından gönderilen otomatik bir iletidir.`,
  },
  ar: {
    subject: (app, code) => `رمز تسجيل الدخول إلى ${app} هو ${code}`,
    heading: 'رمز تسجيل الدخول',
    intro: (app) => `أدخل هذا الرمز في تطبيق ${app} لتسجيل الدخول:`,
    expiry: {
      zero: (n) => `تنتهي صلاحية هذا الرمز خلال ${n} دقيقة.`,
      one: () => 'تنتهي صلاحية هذا الرمز خلال دقيقة واحدة.',
      two: () => 'تنتهي صلاحية هذا الرمز خلال دقيقتين.',
      few: (n) => `تنتهي صلاحية هذا الرمز خلال ${n} دقائق.`,
      many: (n) => `تنتهي صلاحية هذا الرمز خلال ${n} دقيقة.`,
      other: (n) => `تنتهي صلاحية هذا الرمز خلال ${n} دقيقة.`,
    },
    ignore:
      'إذا لم تطلب هذا الرمز، فيمكنك تجاهل هذه الرسالة؛ فربما كتب أحدهم عنوان بريدك الإلكتروني عن طريق الخطأ.',
    noShare: 'حفاظًا على أمانك، لا تشارك هذا الرمز مع أي شخص.',
    footer: (app) => `هذه رسالة تلقائية من ${app}.`,
  },
};

/** CLDR plural selection; numbers stay in ASCII digits in every language. */
export function expirySentence(locale: Locale, minutes: number): string {
  const forms = COPY[locale].expiry;
  const category = new Intl.PluralRules(locale).select(minutes);
  return (forms[category] ?? forms.other)(minutes);
}

export const escapeHtml = (s: string) =>
  s.replace(/[&<>"']/g, (c) => `&#${c.charCodeAt(0)};`);

export interface RenderedEmail {
  subject: string;
  text: string;
  html: string;
}

export function renderLoginCodeEmail(args: {
  appName: string;
  code: string;
  locale: Locale;
  expiresInMinutes: number;
}): RenderedEmail {
  const { appName, code, locale } = args;
  const copy = COPY[locale];
  const rtl = locale === 'ar';
  const expiry = expirySentence(locale, args.expiresInMinutes);

  const text = [
    copy.heading,
    '',
    copy.intro(appName),
    '',
    code,
    '',
    expiry,
    '',
    copy.ignore,
    copy.noShare,
    '',
    '-- ',
    copy.footer(appName),
    '',
  ].join('\n');

  // App names are wrapped in <bdi> so a Latin name keeps its order inside Arabic sentences.
  const app = `<bdi>${escapeHtml(appName)}</bdi>`;
  const withApp = (render: (name: string) => string) => {
    const marker = '\u0000APP\u0000';
    return escapeHtml(render(marker)).split(escapeHtml(marker)).join(app);
  };
  const align = rtl ? 'right' : 'left';
  const fontStack = rtl
    ? "Tahoma,'Segoe UI','Geeza Pro','Noto Naskh Arabic',Arial,sans-serif"
    : "-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,Helvetica,Arial,sans-serif";

  const html = `<!doctype html>
<html lang="${locale}" dir="${rtl ? 'rtl' : 'ltr'}">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<meta name="color-scheme" content="light dark">
<meta name="supported-color-schemes" content="light dark">
<title>${escapeHtml(copy.heading)}</title>
</head>
<body style="margin:0;padding:0;background:#f4f5f7;font-family:${fontStack};color:#16181d;">
<div style="display:none;max-height:0;overflow:hidden;opacity:0;">${escapeHtml(expiry)}</div>
<table role="presentation" width="100%" cellpadding="0" cellspacing="0" style="padding:32px 16px;">
<tr><td align="center">
<table role="presentation" width="100%" cellpadding="0" cellspacing="0" style="max-width:480px;background:#ffffff;border-radius:16px;padding:32px;text-align:${align};" dir="${rtl ? 'rtl' : 'ltr'}">
<tr><td style="font-size:14px;font-weight:600;letter-spacing:0.02em;color:#5a6070;padding-bottom:8px;">${app}</td></tr>
<tr><td style="font-size:22px;font-weight:700;line-height:30px;padding-bottom:16px;">${escapeHtml(copy.heading)}</td></tr>
<tr><td style="font-size:16px;line-height:24px;">${withApp(copy.intro)}</td></tr>
<tr><td align="center" style="padding:24px 0;"><div dir="ltr" style="display:inline-block;font-family:'SF Mono',SFMono-Regular,Menlo,Consolas,'Liberation Mono',monospace;font-size:36px;font-weight:700;letter-spacing:10px;padding:12px 20px;border-radius:12px;background:#f0f2f5;color:#16181d;">${escapeHtml(code)}</div></td></tr>
<tr><td style="font-size:15px;line-height:22px;padding-bottom:16px;">${escapeHtml(expiry)}</td></tr>
<tr><td style="font-size:14px;line-height:21px;color:#5a6070;">${escapeHtml(copy.ignore)}<br>${escapeHtml(copy.noShare)}</td></tr>
<tr><td style="font-size:12px;line-height:18px;color:#8a90a0;padding-top:24px;">${withApp(copy.footer)}</td></tr>
</table>
</td></tr>
</table>
</body>
</html>
`;

  return { subject: copy.subject(appName, code), text, html };
}
