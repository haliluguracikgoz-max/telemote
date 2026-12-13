import { Resend } from 'resend';

import { redact } from '../lib/log';
import { renderLoginCodeEmail, type Locale } from './templates';

export interface LoginCodeMessage {
  to: string;
  code: string;
  locale: Locale;
  expiresInMinutes: number;
  /** Stable per code row, so a retried request never sends the same code twice. */
  idempotencyKey: string;
}

export interface Mailer {
  /** False when RESEND_API_KEY is not configured. */
  readonly enabled: boolean;
  sendLoginCode(message: LoginCodeMessage): Promise<void>;
}

/** The part of the Resend SDK the mailer uses (a fake in tests). */
export interface ResendEmailsClient {
  emails: {
    send(
      payload: { from: string; to: string[]; subject: string; text: string; html: string },
      options?: { idempotencyKey?: string },
    ): Promise<{ error: { name: string; message: string } | null }>;
  };
}

export class ResendMailer implements Mailer {
  readonly enabled = true;

  constructor(
    private readonly client: ResendEmailsClient,
    private readonly from: string,
    private readonly appName: string,
  ) {}

  static create(apiKey: string, from: string, appName: string): ResendMailer {
    return new ResendMailer(new Resend(apiKey) as unknown as ResendEmailsClient, from, appName);
  }

  async sendLoginCode(message: LoginCodeMessage): Promise<void> {
    const email = renderLoginCodeEmail({
      appName: this.appName,
      code: message.code,
      locale: message.locale,
      expiresInMinutes: message.expiresInMinutes,
    });
    const { error } = await this.client.emails.send(
      {
        from: this.from,
        to: [message.to],
        subject: email.subject,
        text: email.text,
        html: email.html,
      },
      { idempotencyKey: `login-code/${message.idempotencyKey}` },
    );
    // Resend errors can quote an address (e.g. the test-sender restriction), so redact them.
    if (error) throw new Error(`resend: ${error.name}: ${redact(error.message)}`);
  }
}

/** Used when RESEND_API_KEY is not configured: email start answers 503 email_unavailable. */
export class DisabledMailer implements Mailer {
  readonly enabled = false;
  async sendLoginCode(): Promise<void> {
    throw new Error('email delivery is not configured (RESEND_API_KEY is missing)');
  }
}
