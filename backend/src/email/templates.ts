/**
 * Localized code emails (en, fr, es, tr, ar), plain text + HTML: the sign-in code and the code
 * that confirms an account deletion on the website.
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

interface DeletionCopy {
  subject: (app: string, code: string) => string;
  heading: string;
  intro: (app: string) => string;
  /** Deletion is final and does not cancel a store subscription. */
  warning: string;
  ignore: string;
}

/** Account deletion code (POST /v1/account/deletion/start); expiry, safety line and footer come from COPY. */
export const DELETION_COPY: Record<Locale, DeletionCopy> = {
  en: {
    subject: (app, code) => `${code} is your ${app} account deletion code`,
    heading: 'Confirm account deletion',
    intro: (app) =>
      `Enter this code to confirm that you want to permanently delete your ${app} account and all of its data:`,
    warning:
      'Deleting your account can’t be undone, and it doesn’t cancel your subscription. To stop future charges, cancel it in the subscription settings of the store where you bought it.',
    ignore: 'If you didn’t ask to delete your account, ignore this email. Your account stays as it is.',
  },
  fr: {
    subject: (app, code) => `${code} est votre code pour supprimer votre compte ${app}`,
    heading: 'Confirmez la suppression de votre compte',
    intro: (app) =>
      `Saisissez ce code pour confirmer la suppression définitive de votre compte ${app} et de toutes ses données${NBSP}:`,
    warning: `Cette suppression est irréversible et ne résilie pas votre abonnement. Pour éviter de nouveaux paiements, résiliez-le dans les réglages d’abonnement de la boutique où vous l’avez souscrit.`,
    ignore: `Si vous n’avez pas demandé la suppression de votre compte, ignorez cet e-mail${NBSP}: votre compte reste inchangé.`,
  },
  es: {
    subject: (app, code) => `${code} es tu código para eliminar tu cuenta de ${app}`,
    heading: 'Confirma la eliminación de tu cuenta',
    intro: (app) =>
      `Escribe este código para confirmar que quieres eliminar de forma permanente tu cuenta de ${app} y todos sus datos:`,
    warning:
      'La eliminación no se puede deshacer y no cancela tu suscripción. Para que no se te vuelva a cobrar, cancélala en la configuración de suscripciones de la tienda donde la compraste.',
    ignore: 'Si no pediste eliminar tu cuenta, ignora este correo. Tu cuenta seguirá igual.',
  },
  tr: {
    subject: (app, code) => `${app} hesap silme kodunuz: ${code}`,
    heading: 'Hesap silme işlemini onaylayın',
    intro: (app) =>
      `${app} hesabınızı ve tüm verilerini kalıcı olarak silmek istediğinizi onaylamak için bu kodu girin:`,
    warning:
      'Hesap silme işlemi geri alınamaz ve aboneliğinizi iptal etmez. Yeniden ücretlendirilmemek için aboneliğinizi, satın aldığınız mağazanın abonelik ayarlarından iptal edin.',
    ignore:
      'Hesabınızı silmeyi siz istemediyseniz bu e-postayı yok sayın. Hesabınız olduğu gibi kalır.',
  },
  ar: {
    subject: (app, code) => `رمز حذف حسابك في ${app} هو ${code}`,
    heading: 'تأكيد حذف الحساب',
    intro: (app) => `أدخل هذا الرمز لتأكيد رغبتك في حذف حسابك في ${app} وجميع بياناته نهائيًا:`,
    warning:
      'لا يمكن التراجع عن حذف الحساب، ولا يؤدي الحذف إلى إلغاء اشتراكك. لتجنّب أي رسوم مستقبلية، ألغِ الاشتراك من إعدادات الاشتراكات في المتجر الذي اشتريته منه.',
    ignore: 'إذا لم تطلب حذف حسابك، فتجاهل هذه الرسالة، وسيبقى حسابك كما هو.',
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

export interface CodeEmailArgs {
  appName: string;
  code: string;
  locale: Locale;
  expiresInMinutes: number;
}

interface CodeEmailParts {
  subject: string;
  heading: string;
  intro: (app: string) => string;
  /** Extra paragraph after the expiry line. */
  warning?: string;
  ignore: string;
}

export function renderLoginCodeEmail(args: CodeEmailArgs): RenderedEmail {
  const copy = COPY[args.locale];
  return renderCodeEmail(args, {
    subject: copy.subject(args.appName, args.code),
    heading: copy.heading,
    intro: copy.intro,
    ignore: copy.ignore,
  });
}

export function renderAccountDeletionCodeEmail(args: CodeEmailArgs): RenderedEmail {
  const copy = DELETION_COPY[args.locale];
  return renderCodeEmail(args, {
    subject: copy.subject(args.appName, args.code),
    heading: copy.heading,
    intro: copy.intro,
    warning: copy.warning,
    ignore: copy.ignore,
  });
}

function renderCodeEmail(args: CodeEmailArgs, parts: CodeEmailParts): RenderedEmail {
  const { appName, code, locale } = args;
  const copy = COPY[locale];
  const rtl = locale === 'ar';
  const expiry = expirySentence(locale, args.expiresInMinutes);

  const text = [
    parts.heading,
    '',
    parts.intro(appName),
    '',
    code,
    '',
    expiry,
    '',
    ...(parts.warning ? [parts.warning, ''] : []),
    parts.ignore,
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
<title>${escapeHtml(parts.heading)}</title>
</head>
<body style="margin:0;padding:0;background:#f4f5f7;font-family:${fontStack};color:#16181d;">
<div style="display:none;max-height:0;overflow:hidden;opacity:0;">${escapeHtml(expiry)}</div>
<table role="presentation" width="100%" cellpadding="0" cellspacing="0" style="padding:32px 16px;">
<tr><td align="center">
<table role="presentation" width="100%" cellpadding="0" cellspacing="0" style="max-width:480px;background:#ffffff;border-radius:16px;padding:32px;text-align:${align};" dir="${rtl ? 'rtl' : 'ltr'}">
<tr><td style="font-size:14px;font-weight:600;letter-spacing:0.02em;color:#5a6070;padding-bottom:8px;">${app}</td></tr>
<tr><td style="font-size:22px;font-weight:700;line-height:30px;padding-bottom:16px;">${escapeHtml(parts.heading)}</td></tr>
<tr><td style="font-size:16px;line-height:24px;">${withApp(parts.intro)}</td></tr>
<tr><td align="center" style="padding:24px 0;"><div dir="ltr" style="display:inline-block;font-family:'SF Mono',SFMono-Regular,Menlo,Consolas,'Liberation Mono',monospace;font-size:36px;font-weight:700;letter-spacing:10px;padding:12px 20px;border-radius:12px;background:#f0f2f5;color:#16181d;">${escapeHtml(code)}</div></td></tr>
<tr><td style="font-size:15px;line-height:22px;padding-bottom:16px;">${escapeHtml(expiry)}</td></tr>
${parts.warning ? `<tr><td style="padding-bottom:16px;"><div style="font-size:15px;line-height:22px;padding:12px 16px;border-radius:12px;background:#fff4e5;color:#5c3b00;">${escapeHtml(parts.warning)}</div></td></tr>\n` : ''}<tr><td style="font-size:14px;line-height:21px;color:#5a6070;">${escapeHtml(parts.ignore)}<br>${escapeHtml(copy.noShare)}</td></tr>
<tr><td style="font-size:12px;line-height:18px;color:#8a90a0;padding-top:24px;">${withApp(copy.footer)}</td></tr>
</table>
</td></tr>
</table>
</body>
</html>
`;

  return { subject: parts.subject, text, html };
}
