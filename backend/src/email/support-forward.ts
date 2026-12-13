import { z } from 'zod';

import { bareAddress, isOnSupportDomain } from './addresses';
import { escapeHtml } from './templates';

/**
 * Forwarding of mail sent to our support mailboxes (issue #18, docs/API.md): what a received
 * email looks like, when it must not be forwarded (mail loops), and the forward itself. Pure
 * functions; the Resend calls are in services/support-mail.ts.
 */

/** Header on every forward. A received email that carries it is never forwarded again. */
export const FORWARD_MARKER_HEADER = 'X-Telemote-Forwarded';

/**
 * Resend accepts 40 MB per email after base64 encoding, which adds a third, so the attachments of
 * one forward stay under 25 MiB. Attachments that do not fit are named in the preface instead.
 */
export const MAX_FORWARD_ATTACHMENT_BYTES = 25 * 1024 * 1024;

/** One page of the attachments list; an email with more is noted in the preface. */
export const MAX_FORWARD_ATTACHMENTS = 100;

const stringList = z
  .array(z.string())
  .nullish()
  .transform((v) => v ?? []);

const nullableString = z
  .string()
  .nullish()
  .transform((v) => v ?? null);

/** GET /emails/receiving/{id}, the fields the forwarder uses. */
export const ReceivedEmailSchema = z.object({
  id: z.string(),
  from: z
    .string()
    .nullish()
    .transform((v) => v ?? ''),
  to: stringList,
  cc: stringList,
  reply_to: stringList,
  received_for: stringList,
  subject: z
    .string()
    .nullish()
    .transform((v) => v ?? ''),
  html: nullableString,
  text: nullableString,
  // An object in Resend's docs (lower-case names). Anything else counts as no headers: the
  // sender-domain check below does not depend on them.
  headers: z
    .unknown()
    .transform((v) =>
      v !== null && typeof v === 'object' && !Array.isArray(v) ? (v as Record<string, unknown>) : {},
    ),
  created_at: nullableString,
});
export type ReceivedEmail = z.output<typeof ReceivedEmailSchema>;

/** GET /emails/receiving/{id}/attachments, one item. */
export const ReceivedAttachmentSchema = z.object({
  id: z.string(),
  filename: nullableString,
  size: z.number().nonnegative(),
  content_type: nullableString,
  content_disposition: nullableString,
  content_id: nullableString,
  download_url: z.string(),
});
export type ReceivedAttachment = z.output<typeof ReceivedAttachmentSchema>;

/** Values of a header, matched case-insensitively (a header may be one string or several). */
export function headerValues(headers: Record<string, unknown>, name: string): string[] {
  const wanted = name.toLowerCase();
  const values: string[] = [];
  for (const [key, value] of Object.entries(headers)) {
    if (key.toLowerCase() !== wanted) continue;
    if (typeof value === 'string') values.push(value);
    else if (Array.isArray(value)) values.push(...value.filter((v) => typeof v === 'string'));
  }
  return values;
}

/** First word of a structured header value (`auto-replied; x=y (comment)` -> `auto-replied`). */
const firstToken = (value: string) => /^\s*([A-Za-z0-9_-]*)/.exec(value)?.[1]?.toLowerCase() ?? '';

/** RFC 3834 `Auto-Submitted` other than `no`, or a common pre-RFC auto-reply marker. */
function isAutomatic(headers: Record<string, unknown>): boolean {
  if (headerValues(headers, 'auto-submitted').some((v) => firstToken(v) !== 'no')) return true;
  if (headerValues(headers, 'x-autoreply').length > 0) return true;
  if (headerValues(headers, 'x-autorespond').length > 0) return true;
  return headerValues(headers, 'precedence').some((v) => firstToken(v) === 'auto_reply');
}

export type LoopReason = 'forward_marker' | 'own_domain_sender' | 'auto_submitted';

/** Why forwarding this email could start a mail loop, or null when it may be forwarded. */
export function loopReason(email: ReceivedEmail): LoopReason | null {
  if (headerValues(email.headers, FORWARD_MARKER_HEADER).length > 0) return 'forward_marker';
  const senders = [email.from, ...headerValues(email.headers, 'from')];
  if (senders.some(isOnSupportDomain)) return 'own_domain_sender';
  if (isAutomatic(email.headers)) return 'auto_submitted';
  return null;
}

export interface ForwardAttachment {
  filename: string;
  content: Buffer;
  contentType?: string;
  /** Set for inline parts, so `cid:` references in the HTML keep working. */
  contentId?: string;
}

export interface SkippedAttachment {
  filename: string;
  size: number;
}

/** Everything of a forward except its sender and recipient (Resend send payload, SDK names). */
export interface ForwardContent {
  subject: string;
  text?: string;
  html?: string;
  replyTo?: string[];
  headers: Record<string, string>;
  attachments?: ForwardAttachment[];
}

// C0 and C1 controls plus the Unicode line and paragraph separators.
const CONTROL_RE = /[\u0000-\u001f\u007f-\u009f\u2028\u2029]+/g;

/** One line of untrusted header text: no control characters, bounded length. */
export function cleanLine(value: string, max: number): string {
  const flat = value.replace(CONTROL_RE, ' ').replace(/\s+/g, ' ').trim();
  return flat.length > max ? `${flat.slice(0, max - 1)}…` : flat;
}

/** Name of an attachment as sent: the original name, or a neutral one when it has none. */
export function attachmentName(attachment: ReceivedAttachment, index: number): string {
  const name = cleanLine(attachment.filename ?? '', 200);
  if (name) return name;
  return `${attachment.content_disposition === 'inline' ? 'inline' : 'attachment'}-${index + 1}`;
}

/** The part should be sent inline: it is marked inline (or unmarked) and has a content id. */
export function inlineContentId(attachment: ReceivedAttachment): string | undefined {
  const id = attachment.content_id?.trim().replace(/^<|>$/g, '');
  if (!id) return undefined;
  const disposition = attachment.content_disposition?.toLowerCase() ?? 'inline';
  return disposition === 'inline' ? cleanLine(id, 200) : undefined;
}

const isSendableAddress = (address: string | null): address is string =>
  address !== null && z.email().safeParse(address).success;

/** Where replies go: the original Reply-To, else the original sender (bare addresses). */
function replyAddresses(email: ReceivedEmail): string[] {
  const replyTo = [...new Set(email.reply_to.map(bareAddress).filter(isSendableAddress))];
  if (replyTo.length > 0) return replyTo.slice(0, 5);
  const sender = [email.from, ...headerValues(email.headers, 'from')]
    .map(bareAddress)
    .find(isSendableAddress);
  return sender ? [sender] : [];
}

const megabytes = (bytes: number) => `${(bytes / (1024 * 1024)).toFixed(1)} MB`;

/** Inserts `fragment` right after the opening <body> tag, or in front when there is none. */
function prependToHtml(html: string, fragment: string): string {
  const body = /<body\b[^>]*>/i.exec(html);
  if (!body) return fragment + html;
  const at = body.index + body[0].length;
  return html.slice(0, at) + fragment + html.slice(at);
}

/**
 * The forward of a received email: original subject, text and HTML, preceded by a short preface
 * naming the sender (every forward comes from the same support address), with Reply-To set to
 * the original sender and the marker header. Deterministic for the same input, so a retry sends
 * the same payload under the same Resend idempotency key.
 */
export function buildForwardContent(
  email: ReceivedEmail,
  attachments: ForwardAttachment[],
  skipped: SkippedAttachment[],
  moreAttachmentsThanListed: boolean,
): ForwardContent {
  const subject = cleanLine(email.subject, 500) || '(no subject)';
  const rows: [string, string][] = [];
  const add = (label: string, value: string | undefined) => {
    const line = cleanLine(value ?? '', 600);
    if (line) rows.push([label, line]);
  };
  add('From', headerValues(email.headers, 'from')[0] ?? email.from);
  add('Date', headerValues(email.headers, 'date')[0] ?? email.created_at ?? undefined);
  add('Subject', subject);
  add('To', email.to.join(', '));
  add('Cc', email.cc.join(', '));

  const notes: string[] = [];
  if (skipped.length > 0) {
    const names = skipped.map((s) => `${s.filename} (${megabytes(s.size)})`).join(', ');
    notes.push(
      `Not attached (over ${megabytes(MAX_FORWARD_ATTACHMENT_BYTES)} in total): ${names}. ` +
        'Open the email in the Resend dashboard (Emails, Receiving) to get them.',
    );
  }
  if (moreAttachmentsThanListed) {
    notes.push(
      `The email has more than ${MAX_FORWARD_ATTACHMENTS} attachments; only the first ` +
        `${MAX_FORWARD_ATTACHMENTS} were considered.`,
    );
  }

  const title = '---------- Forwarded message ----------';
  const prefaceText = [title, ...rows.map(([k, v]) => `${k}: ${v}`), ...notes].join('\n');
  const prefaceHtml =
    '<div style="font-family:-apple-system,Segoe UI,Helvetica,Arial,sans-serif;font-size:13px;' +
    'line-height:1.5;color:#555;border-bottom:1px solid #ddd;padding:0 0 8px;margin:0 0 16px;">' +
    [
      escapeHtml(title),
      ...rows.map(([k, v]) => `<b>${escapeHtml(k)}:</b> ${escapeHtml(v)}`),
      ...notes.map((n) => `<i>${escapeHtml(n)}</i>`),
    ].join('<br>') +
    '</div>';

  const content: ForwardContent = {
    subject,
    headers: { [FORWARD_MARKER_HEADER]: '1', 'Auto-Submitted': 'auto-forwarded' },
  };
  if (email.html !== null && email.html.trim() !== '') {
    content.html = prependToHtml(email.html, prefaceHtml);
    if (email.text !== null && email.text.trim() !== '') {
      content.text = `${prefaceText}\n\n${email.text}`;
    }
  } else {
    content.text = email.text ? `${prefaceText}\n\n${email.text}` : prefaceText;
  }
  const replyTo = replyAddresses(email);
  if (replyTo.length > 0) content.replyTo = replyTo;
  if (attachments.length > 0) content.attachments = attachments;
  return content;
}
